package com.shanshui.performance.fps

import com.shanshui.performance.core.AtomicFileWriter
import com.shanshui.performance.identity.RuntimeIdentity
import com.shanshui.performance.network.FpsMetricEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/** 挂起快照同时保留原始累计和当时信封，升级后无需重新读取身份。 */
private data class SuspensionDiskRecord(
    /** 未封顶快照。 */ val sample: SuspensionSnapshot,
    /** 原运行身份及快照对应的可恢复事件。 */ val record: FpsQueuedRecord,
)

/** 当前运行内按场景和刷新率合并的 FPS 原始聚合记录。 */
internal data class FpsAggregateRecord(
    val eventId: String,
    val sessionId: String,
    /** 旧 current.json 可能没有此字段，因此恢复阶段允许为空并交给服务端拒绝。 */
    val processId: String?,
    val scene: String,
    val algorithmVersion: String,
    val refreshRateHz: Double,
    val activeDurationNs: Long,
    val uiRefreshFrameCount: Long,
    val totalFrameDurationNs: Long,
    val maxFrameDurationNs: Long,
    val callbackDropCount: Long,
    val occurredAtMillis: Long,
    val lastSampleAtMillis: Long,
)

/** 封存队列中带重试状态的 FPS 事件。 */
internal data class FpsQueuedRecord(
    val event: FpsMetricEvent,
    val createdAtMillis: Long,
    val attempts: Int = 0,
    val nextAttemptAtMillis: Long = 0L,
)

/** 队列读取时同时携带事件文件，便于确认、重试和隔离。 */
internal data class FpsQueueItem(
    val record: FpsQueuedRecord,
    val file: File,
)

/** 当前会话快照文件结构。 */
private data class FpsCurrentFile(
    val sessionId: String,
    val records: List<FpsAggregateRecord>,
)

/**
 * FPS 当前会话快照和封存事件队列。
 *
 * 所有公开方法都同步保护内存状态；实际磁盘操作发生在调用方的后台线程，
 * 只有帧回调触发的内存合并会在采集线程快速持锁完成。
 */
internal class FpsEventStore(
    private val root: File,
    private val eventBuilder: (FpsAggregateRecord) -> FpsMetricEvent,
    private val diskQuotaBytes: Long,
    private val eventTtlMillis: Long,
    private val logger: (() -> String) -> Unit = {},
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create(),
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** 文件步骤故障注入。 */
    private val beforeStage: (String) -> Unit = {},
) {
    private val eventsDirectory = File(root, EVENTS_DIRECTORY_NAME)
    private val deadLetterDirectory = File(root, DEAD_LETTER_DIRECTORY_NAME)
    private val currentFile = File(root, CURRENT_FILE_NAME)
    private val records = LinkedHashMap<String, FpsAggregateRecord>()
    /** 当前会话 ID，只有 startSession 后才允许合并帧统计。 */
    private var sessionId: String = ""

    /** 当前进程 ID，和当前会话一起写入每个新的聚合桶。 */
    private var processId: String = ""
    private val operationCount = AtomicLong(0L)

    /** 最后接收的进程内提交序号，忽略延迟到达的快照。 */
    private var lastRevision = 0L
    /** 仅保留尚未成功写入 pending 的冻结数据。 */
    private val frozen = linkedMapOf<String, SuspensionDiskRecord>()
    /** 仅在首次冻结成功时累计诊断。 */
    internal var clippedSegments = 0L
        private set

    /** 保存原始快照或冻结封存项，所有操作由已有持久化线程顺序提交。 */
    @Synchronized fun persistSuspension(sample: SuspensionSnapshot, event: FpsMetricEvent, final: Boolean) {
        require(sample.eventId == event.eventId && event.foregroundSuspensionSummary != null)
        if (sample.revision <= lastRevision) return
        lastRevision = sample.revision
        val id = sample.eventId // 快照和冻结项共用稳定编号。
        val record = SuspensionDiskRecord(sample, FpsQueuedRecord(event, clock()))
        if (eventFile(id).exists() || pending(id).exists() || id in frozen) return
        if (final) {
            frozen[id] = record
            publish(id)
        } else {
            AtomicFileWriter.write(snapshotFile(id), gson.toJson(record))
        }
        enforceQuotaLocked()
    }

    /** 待发布与正式文件位于同一目录，避免跨文件系统复制。 */
    private fun pending(id: String) = File(eventsDirectory, "$id.pending")

    /** 每段独立快照。 */
    private fun snapshotFile(id: String) = File(eventsDirectory, "$id.snapshot")

    /** 读取并校验本地证据，损坏项单独隔离。 */
    private fun readSnapshot(file: File): SuspensionDiskRecord? {
        if (!file.isFile) return null
        return runCatching {
            val saved = gson.fromJson(file.readText(), SuspensionDiskRecord::class.java)
            val sample = saved.sample // 原始纳秒用于恢复后判断截断。
            val event = saved.record.event // 冻结身份不能由新运行覆盖。
            require(event.eventId == file.nameWithoutExtension && sample.eventId == event.eventId)
            require(event.validPayload() && event.occurredAt == sample.occurredAt)
            require(event.foregroundSuspensionSummary == com.shanshui.performance.network.SuspensionPayload(
                sample.foregroundMs, sample.durationMs, sample.count))
            saved
        }.getOrElse {
            isolate(file)
            null
        }
    }

    /** 损坏证据不参与恢复和上传。 */
    private fun isolate(file: File) {
        val moved = file.renameTo(File(deadLetterDirectory, "corrupt-${idGenerator()}.json"))
        logger { "指标记录损坏，隔离成功=$moved" }
    }

    /** 先冻结再清快照，最后原子重命名。任何失败都保留可重试证据。 */
    private fun publish(id: String) {
        runCatching {
            val target = eventFile(id) // 唯一可见文件。
            val temp = pending(id) // 完整冻结载荷。
            val snapshot = snapshotFile(id) // 只清理同一段。
            // 同一份文件只解析一次。读取失败且原件仍在时，不能从旧快照覆盖它。
            val published = target.exists() && readQueuedRecord(target) != null
            val staged = temp.exists() && readQueuedRecord(temp) != null
            if (target.exists()) {
                check(published)
                check(!snapshot.exists() || snapshot.delete())
                check(!temp.exists() || temp.delete())
                frozen.remove(id)
                return
            }
            if (!staged) {
                check(!temp.exists())
                val saved = frozen[id] ?: readSnapshot(snapshot) ?: return
                frozen[id] = saved
                beforeStage("write")
                AtomicFileWriter.write(temp, gson.toJson(saved.record))
                check(readQueuedRecord(temp) != null)
                if (saved.sample.rawNs > saved.sample.foregroundNs) {
                    clippedSegments++
                    logger { "挂起封顶累计次数=$clippedSegments" }
                }
            }
            frozen.remove(id)
            if (snapshot.exists()) {
                beforeStage("delete")
                check(snapshot.delete())
            }
            beforeStage("rename")
            check(!target.exists() && temp.renameTo(target))
            logger { "挂起区间发布成功" }
        }.onFailure { logger { "挂起区间待重试，原因=${it.javaClass.simpleName}" } }
    }

    /** 冷启动恢复快照；运行时只能重试已开始封存的项。 */
    @Synchronized fun retrySuspensions(recover: Boolean = false) {
        val ids = frozen.keys.toMutableSet() // 先重试内存中的冻结项。
        eventsDirectory.listFiles().orEmpty().forEach { file ->
            if (!file.isFile) return@forEach
            val id = file.nameWithoutExtension // 同一逻辑事件只重试一次。
            if (!id.matches(EVENT_ID_PATTERN)) return@forEach
            // 已有正式文件时重试清理残留快照，避免先前删除失败导致永久不可见。
            if (recover && file.extension == EVENT_FILE_EXTENSION || file.extension == "pending" ||
                file.extension == "snapshot" && (recover || eventFile(id).exists())
            ) ids.add(id)
        }
        ids.filter { it.matches(EVENT_ID_PATTERN) }.forEach(::publish)
        enforceQuotaLocked()
    }

    /** 淘汰按逻辑事件进行，先删除快照，避免冷启动复活。 */
    private fun discard(id: String): Boolean {
        val snapshot = snapshotFile(id) // 快照删除失败时保留冻结证据。
        if (snapshot.exists() && !snapshot.delete()) return false
        frozen.remove(id)
        return listOf(pending(id), eventFile(id)).all { !it.exists() || it.delete() }
    }

    /** 当前会话快照不能提前上传；残留快照清理失败时正式文件也不可见。 */
    private fun visible(file: File): Boolean {
        val id = file.nameWithoutExtension
        return !snapshotFile(id).exists() && !pending(id).exists()
    }

    init {
        require(root.exists() || root.mkdirs()) { "Unable to create FPS queue directory" }
        require(eventsDirectory.exists() || eventsDirectory.mkdirs()) {
            "Unable to create FPS events directory"
        }
        require(deadLetterDirectory.exists() || deadLetterDirectory.mkdirs()) {
            "Unable to create FPS dead-letter directory"
        }
    }

    /**
     * 启动一个新会话，并把上次未封存的 current.json 原子转成不可变事件。
     * 新会话使用调用方传入的进程级身份，避免各 Reporter 分别生成 processId。
     */
    @Synchronized
    fun startSession(identity: RuntimeIdentity) {
        require(identity.sessionId.isNotBlank()) { "FPS sessionId must not be blank" }
        require(identity.processId.isNotBlank()) { "FPS processId must not be blank" }
        retrySuspensions(recover = true)
        recoverPreviousSession()
        sessionId = identity.sessionId
        processId = identity.processId
        records.clear()
        persistCurrentLocked()
        logger { "fps store session started; previous current session sealed" }
    }

    /** 仅补传时封存上次会话的数据，继续使用原事件身份。 */
    @Synchronized
    fun restorePendingSession() {
        retrySuspensions(recover = true)
        recoverPreviousSession()
    }

    /** 将单个页面统计区间合并到当前会话的场景/刷新率桶。 */
    @Synchronized
    fun merge(summary: FpsWindowSummary) {
        require(sessionId.isNotBlank()) { "FPS store session is not started" }
        val key = bucketKey(summary)
        val previous = records[key]
        records[key] = if (previous == null) {
            FpsAggregateRecord(
                eventId = idGenerator(),
                sessionId = sessionId,
                processId = processId,
                scene = summary.scene,
                algorithmVersion = summary.algorithmVersion,
                refreshRateHz = normalizedRefreshRateValue(summary.refreshRateHz),
                activeDurationNs = summary.activeDurationNs,
                uiRefreshFrameCount = summary.uiRefreshFrameCount,
                totalFrameDurationNs = summary.totalFrameDurationNs,
                maxFrameDurationNs = summary.maxFrameDurationNs,
                callbackDropCount = summary.callbackDropCount,
                occurredAtMillis = summary.firstSampleAtMillis,
                lastSampleAtMillis = summary.lastSampleAtMillis,
            )
        } else {
            previous.copy(
                activeDurationNs = saturatingAdd(previous.activeDurationNs, summary.activeDurationNs),
                uiRefreshFrameCount = saturatingAdd(
                    previous.uiRefreshFrameCount,
                    summary.uiRefreshFrameCount,
                ),
                totalFrameDurationNs = saturatingAdd(
                    previous.totalFrameDurationNs,
                    summary.totalFrameDurationNs,
                ),
                maxFrameDurationNs = max(previous.maxFrameDurationNs, summary.maxFrameDurationNs),
                callbackDropCount = saturatingAdd(
                    previous.callbackDropCount,
                    summary.callbackDropCount,
                ),
                occurredAtMillis = minOf(
                    previous.occurredAtMillis,
                    summary.firstSampleAtMillis,
                ),
                lastSampleAtMillis = max(previous.lastSampleAtMillis, summary.lastSampleAtMillis),
            )
        }
        operationCount.incrementAndGet()
    }

    /** 将当前会话快照原子写盘，不改变事件 ID，支持进程异常后的恢复。 */
    @Synchronized
    fun snapshot() {
        if (sessionId.isBlank()) {
            return
        }
        persistCurrentLocked()
        logger { "fps store snapshot saved recordCount=${records.size}" }
    }

    /** 封存当前会话的所有桶；重复调用不会生成新的 eventId。 */
    @Synchronized
    fun sealCurrent(): Int {
        if (records.isEmpty()) {
            persistCurrentLocked()
            return 0
        }
        var sealed = 0
        records.values.forEach { aggregate ->
            val event = eventBuilder(aggregate)
            val target = eventFile(event.eventId)
            if (!target.exists()) {
                AtomicFileWriter.write(
                    target,
                    gson.toJson(FpsQueuedRecord(event, clock())),
                )
                sealed += 1
            } else {
                logger { "fps event already sealed; keep existing file" }
            }
        }
        records.clear()
        persistCurrentLocked()
        enforceQuotaLocked()
        logger { "fps store sealed records=$sealed" }
        return sealed
    }

    /** 返回下一批到期可发送的 FPS 事件。 */
    @Synchronized
    fun peekBatch(limit: Int, nowMillis: Long = clock()): List<FpsQueueItem> {
        require(limit > 0) { "limit must be positive" }
        return listEventFiles()
            .mapNotNull { file -> readQueuedRecord(file) }
            .filter { it.record.nextAttemptAtMillis <= nowMillis }
            .sortedWith(compareBy<FpsQueueItem> { it.record.createdAtMillis }.thenBy {
                it.record.event.eventId
            })
            .take(limit)
    }

    /** 返回当前封存事件数量。 */
    @Synchronized
    fun count(): Int = listEventFiles().size

    /** 删除已被服务端 accepted 或 duplicate 确认的事件。 */
    @Synchronized
    fun acknowledge(eventIds: Collection<String>) {
        eventIds.forEach { eventId ->
            eventFile(eventId).takeIf { it.exists() && visible(it) }?.delete()
        }
        logger { "fps queue acknowledged count=${eventIds.size}" }
    }

    /** 更新失败事件的尝试次数和下次重试时间，保留原始 eventId。 */
    @Synchronized
    fun markRetry(items: Collection<FpsQueueItem>, nextAttemptAtMillis: Long) {
        items.forEach { item ->
            if (!item.file.exists()) {
                return@forEach
            }
            val updated = item.record.copy(
                attempts = (item.record.attempts + 1).coerceAtMost(MAX_ATTEMPTS),
                nextAttemptAtMillis = nextAttemptAtMillis,
            )
            AtomicFileWriter.write(item.file, gson.toJson(updated))
        }
        logger { "fps queue retry scheduled count=${items.size}" }
    }

    /** 把永久失败或损坏事件移动到 dead-letter，避免阻塞合法指标。 */
    @Synchronized
    fun moveToDeadLetter(items: Collection<FpsQueueItem>, reason: String) {
        val safeReason = reason.replace(UNSAFE_REASON_REGEX, "_").take(MAX_REASON_LENGTH)
        items.forEach { item ->
            if (!item.file.exists()) {
                return@forEach
            }
            val target = File(
                deadLetterDirectory,
                "${item.record.event.eventId}-$safeReason-${idGenerator().take(8)}.json",
            )
            if (!item.file.renameTo(target)) {
                logger { "fps dead-letter move failed" }
            }
        }
        logger { "fps queue isolated permanent events count=${items.size} reason=$safeReason" }
    }

    /** 清理超过保留期的封存事件，避免长期离线导致队列无限增长。 */
    @Synchronized
    fun expireOlderThan(nowMillis: Long = clock()) {
        val cutoff = nowMillis - eventTtlMillis
        frozen.filterValues { it.record.createdAtMillis < cutoff }.keys.toList().forEach(::discard)
        queueFiles().forEach { file ->
            val record = readQueuedRecord(file)?.record ?: return@forEach
            if (record.createdAtMillis < cutoff) {
                if (discard(record.event.eventId)) logger { "指标队列已清除过期项" }
            }
        }
    }

    /** 返回用于测试和诊断的内存合并操作计数，不进入任何上报载荷。 */
    @Synchronized
    fun mergeOperationCount(): Long = operationCount.get()

    /** 读取并封存上次异常终止留下的 current.json。 */
    private fun recoverPreviousSession() {
        if (!currentFile.isFile) {
            return
        }
        val current = runCatching {
            // Gson 可以绕过 Kotlin 非空构造约束；旧混淆字段或缺失字段必须按损坏快照隔离。
            val snapshot = gson.fromJson(
                currentFile.readText(StandardCharsets.UTF_8), FpsCurrentFile::class.java,
            ) ?: return@runCatching null
            requireNotNull(snapshot.sessionId)
            requireNotNull(snapshot.records).forEach { aggregate ->
                requireNotNull(aggregate)
                require(!aggregate.eventId.isNullOrBlank())
                requireNotNull(aggregate.sessionId)
                requireNotNull(aggregate.scene)
                requireNotNull(aggregate.algorithmVersion)
            }
            snapshot
        }.getOrNull()
        if (current == null) {
            moveMalformedCurrent()
            return
        }
        current.records.forEach { aggregate ->
            val event = eventBuilder(aggregate)
            val target = eventFile(event.eventId)
            if (!target.exists()) {
                AtomicFileWriter.write(target, gson.toJson(FpsQueuedRecord(event, clock())))
            }
        }
        AtomicFileWriter.write(currentFile, gson.toJson(FpsCurrentFile("", emptyList())))
        enforceQuotaLocked()
        logger { "fps previous current.json recovered records=${current.records.size}" }
    }

    /** 将当前记录移动到 dead-letter，保证损坏快照不会阻止新会话启动。 */
    private fun moveMalformedCurrent() {
        val target = File(deadLetterDirectory, "current-corrupt-${idGenerator().take(8)}.json")
        if (!currentFile.renameTo(target)) {
            currentFile.delete()
        }
        logger { "fps current.json was malformed and isolated" }
    }

    /** 在锁内持久化 current.json。 */
    private fun persistCurrentLocked() {
        AtomicFileWriter.write(
            currentFile,
            gson.toJson(FpsCurrentFile(sessionId, records.values.toList())),
        )
    }

    /** 根据事件大小删除最旧封存事件，保留当前快照和最新队列。 */
    private fun enforceQuotaLocked() {
        var totalBytes = queueFiles().sumOf { it.length() }
        if (totalBytes <= diskQuotaBytes) {
            return
        }
        queueFiles()
            .sortedBy { it.lastModified() }
            .forEach { file ->
                if (totalBytes <= diskQuotaBytes) {
                    return@forEach
                }
                val length = file.length()
                if (discard(file.nameWithoutExtension)) {
                    totalBytes -= length
                    logger { "指标队列配额淘汰一项" }
                }
            }
    }

    /** 列出事件目录中的 JSON 文件。 */
    private fun listEventFiles(): List<File> = queueFiles().filter { it.extension == EVENT_FILE_EXTENSION && visible(it) }

    /** 冻结项与正式记录共用磁盘上限。 */
    private fun queueFiles(): List<File> {
        return eventsDirectory.listFiles { file ->
            file.isFile && (file.extension == EVENT_FILE_EXTENSION || file.extension == "pending")
        }.orEmpty().toList()
    }

    /** 安全读取单个封存事件，损坏文件在队列锁内隔离。 */
    private fun readQueuedRecord(file: File): FpsQueueItem? {
        // 读取故障交给调用方重试，只有成功读取后校验失败才隔离。
        val content = try {
            file.readText(StandardCharsets.UTF_8)
        } catch (failure: java.io.IOException) {
            logger { "指标记录暂不可读，保留待重试 type=${failure.javaClass.simpleName}" }
            return null
        }
        val record = runCatching {
            gson.fromJson(content, FpsQueuedRecord::class.java).also {
                require(it.event.eventId == file.nameWithoutExtension && it.event.validPayload())
            }
        }.getOrNull()
        if (record == null || record.event.eventId.isBlank()) {
            isolate(file)
            return null
        }
        return FpsQueueItem(record, file)
    }

    /** 根据事件 ID定位队列文件，并限制文件名字符集。 */
    private fun eventFile(eventId: String): File {
        require(eventId.matches(EVENT_ID_PATTERN)) { "FPS eventId contains unsupported characters" }
        return File(eventsDirectory, "$eventId.$EVENT_FILE_EXTENSION")
    }

    /** 返回稳定的场景/算法/刷新率合并键。 */
    private fun bucketKey(summary: FpsWindowSummary): String {
        return buildString {
            append(summary.scene)
            append('\u0000')
            append(summary.algorithmVersion)
            append('\u0000')
            append(normalizedRefreshRate(summary.refreshRateHz))
        }
    }

    /** 将设备返回的微小刷新率抖动归并到同一个刷新率桶。 */
    private fun normalizedRefreshRate(value: Double): String {
        return "%.3f".format(java.util.Locale.US, value)
    }

    /** 将刷新率文本桶还原成事件中使用的稳定 Double 值。 */
    private fun normalizedRefreshRateValue(value: Double): Double {
        return normalizedRefreshRate(value).toDouble()
    }

    /** 在 Long 溢出时饱和相加，保证持久化字段始终非负。 */
    private fun saturatingAdd(first: Long, second: Long): Long {
        if (second <= 0L) {
            return first
        }
        return if (Long.MAX_VALUE - first < second) Long.MAX_VALUE else first + second
    }

    private companion object {
        const val EVENTS_DIRECTORY_NAME = "events"
        const val DEAD_LETTER_DIRECTORY_NAME = "dead-letter"
        const val CURRENT_FILE_NAME = "current.json"
        const val EVENT_FILE_EXTENSION = "json"
        const val MAX_ATTEMPTS = 1_000
        const val MAX_REASON_LENGTH = 128
        val EVENT_ID_PATTERN = Regex("[A-Za-z0-9._-]{1,128}")
        val UNSAFE_REASON_REGEX = Regex("[^A-Za-z0-9._-]")
    }
}
