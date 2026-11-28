package com.shanshui.performance.anr

import android.os.SystemClock
import com.shanshui.performance.LooperMonitor
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock

/** 在目标 Looper 线程聚合消息，在采样线程即时读取有界副本。 */
internal class AnrDispatchRecorder(
    /** 用于采样时间和覆盖缺口的单调时钟。 */
    private val elapsedNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    /** 在消息执行线程读取的线程 CPU 毫秒。 */
    private val cpuMillis: () -> Long? = { SystemClock.currentThreadTimeMillis() },
    /** 用于展示的采样墙上时间。 */
    private val wallMillis: () -> Long = System::currentTimeMillis,
) : LooperMonitor.CoverageListener {
    /** 内存状态的短临界区，采样线程只尝试一次。 */
    private val lock = ReentrantLock()
    /** 关闭后拒绝迟到的调度回调和采样。 */
    private var closed = false
    /** 按结束顺序保存的有界历史。 */
    private val history = ArrayDeque<Entry>()
    /** 当前执行消息。 */
    private var active: Active? = null
    /** 尚未达到结算阈值的短消息组。 */
    private var group: Entry? = null
    /** 上一已完整观察消息的结束时间。 */
    private var previousEndNs: Long? = null
    /** 最近一次已知覆盖中断的检测时间。 */
    private var lastGapNs: Long? = null
    /** 最近一次被容量淘汰的记录终点。 */
    private var lastDroppedEndNs: Long? = null

    /** 尚未结束的消息，只临时保留有限长度的开始日志以识别类名。 */
    private data class Active(
        /** 消息开始的单调纳秒。 */ val startNs: Long,
        /** 消息开始时的 CPU 毫秒。 */ val cpuStartMs: Long?,
        /** 用于提取类名的受限开始日志。 */ val log: String,
    )

    /** 内部历史记录使用单调时钟，采样后再转换成相对偏移。 */
    private data class Entry(
        /** 历史记录类型。 */ val type: String,
        /** 起点的单调纳秒。 */ val startNs: Long,
        /** 终点的单调纳秒。 */ val endNs: Long,
        /** 真实执行或间隔纳秒。 */ val wallNs: Long,
        /** 真实 CPU 毫秒，缺失时为空。 */ val cpuMs: Long?,
        /** 消息数量。 */ val count: Int,
        /** 已识别的 Handler 类名。 */ val handler: String? = null,
        /** 已识别的 Callback 类名。 */ val callback: String? = null,
    )

    /** 已在锁内复制的状态，后续转换不阻塞主线程。 */
    private data class Copy(
        /** 采样点的单调纳秒。 */ val capturedNs: Long,
        /** 采样点的墙上毫秒。 */ val capturedAt: Long,
        /** 已复制的窗口内历史。 */ val entries: List<Entry>,
        /** 已复制的执行中消息。 */ val active: Active?,
        /** 窗口内是否存在已知覆盖缺口。 */ val hasGap: Boolean,
        /** 条数限制是否造成截断。 */ val truncated: Boolean,
    )

    /** 保存消息起点，并按已观测到的间隔切开短消息组。 */
    override fun onMessageBegin(log: String, beginNs: Long) {
        /** 本条消息开始时的主线程 CPU 时钟。 */
        val cpuStart = readCpu()
        lock.lock()
        try {
            if (closed) return
            if (active != null) interruptCoverage(beginNs)
            /** 可连续观测的上一条消息终点。 */ val previous = previousEndNs
            if (previous != null && beginNs - previous > GAP_NS) {
                flushGroup()
                append(Entry("dispatch_gap", previous, beginNs, beginNs - previous, null, 0))
            }
            active = Active(beginNs, cpuStart, log.take(MAX_LOG_CHARS))
        } finally {
            lock.unlock()
        }
    }

    /** 在消息结束时先判定长消息，再分别累计短消息。 */
    override fun onMessageEnd(log: String, beginNs: Long, endNs: Long) {
        /** 本条消息结束时的主线程 CPU 时钟。 */
        val cpuEnd = readCpu()
        lock.lock()
        try {
            if (closed) return
            /** 与结束边界对应的开始状态。 */ val current = active
            if (current == null || current.startNs != beginNs || endNs < beginNs) {
                interruptCoverage(endNs)
                return
            }
            active = null
            /** 只计消息执行区间的单调耗时。 */ val wall = endNs - beginNs
            /** 仅当两个端点都可读取时计算 CPU 耗时。 */
            val cpu = if (current.cpuStartMs != null && cpuEnd != null && cpuEnd >= current.cpuStartMs) {
                cpuEnd - current.cpuStartMs
            } else null
            if (wall > LONG_NS) {
                flushGroup()
                /** 可识别的 Handler 和 Callback。 */ val names = identify(current.log)
                append(Entry("long_message", beginNs, endNs, wall, cpu, 1, names.first, names.second))
            } else {
                /** 已累计但尚未结算的短消息。 */ val pending = group
                group = if (pending == null) Entry("short_group", beginNs, endNs, wall, cpu, 1) else {
                    pending.copy(endNs = endNs, wallNs = pending.wallNs + wall,
                        cpuMs = if (pending.cpuMs != null && cpu != null) pending.cpuMs + cpu else null,
                        count = pending.count + 1)
                }
                if (group!!.wallNs >= GROUP_NS) flushGroup()
            }
            previousEndNs = endNs
        } finally {
            lock.unlock()
        }
    }

    /** 丢弃跨已知覆盖断点的执行状态和间隔配对。 */
    override fun onCoverageGap() {
        lock.lock()
        try {
            if (closed) return
            interruptCoverage(elapsedNanos())
        } finally {
            lock.unlock()
        }
    }

    /** 立即复制有界状态；竞争时返回受控的不可用结果。 */
    fun snapshot(attachment: LooperMonitor.AttachmentState): AnrDispatchTimeline {
        if (!lock.tryLock()) return unavailable("snapshot_busy")
        /** 采样线程在锁内取得的稳定副本。 */ val copy: Copy
        try {
            if (closed) return unavailable("interrupted")
            /** 窗口和偏移使用同一采样点。 */
            val capturedNs = elapsedNanos()
            /** 与单调采样点相邻读取的展示时间。 */
            val capturedAt = wallMillis()
            /** 窗口左边界。 */
            val cutoff = capturedNs - WINDOW_NS
            /** 与观察窗口相交的有序记录。 */
            val entries = history.filter { it.endNs >= cutoff }.toMutableList()
            group?.takeIf { it.endNs >= cutoff }?.let(entries::add)
            /** 窗口内是否有记录被容量淘汰。 */ var truncated = lastDroppedEndNs?.let { it >= cutoff } == true
            if (entries.size > MAX_HISTORY) {
                entries.removeAt(0)
                truncated = true
            }
            copy = Copy(capturedNs, capturedAt, entries, active,
                lastGapNs?.let { it >= cutoff } == true, truncated)
        } finally {
            lock.unlock()
        }
        if (attachment == LooperMonitor.AttachmentState.PENDING) return unavailable("not_ready")
        if (attachment != LooperMonitor.AttachmentState.ATTACHED && copy.entries.isEmpty()) {
            return unavailable(if (attachment == LooperMonitor.AttachmentState.CLOSED) "interrupted" else "printer_unavailable")
        }
        /** 本次快照可观察到的受控限制。 */ val reasons = mutableListOf<String>()
        if (copy.hasGap || attachment != LooperMonitor.AttachmentState.ATTACHED) reasons.add("coverage_gap")
        if (copy.truncated) reasons.add("record_limit")
        /** 相对于采样点的历史记录。 */ val records = copy.entries.map { it.toRecord(copy.capturedNs) }
        /** 已确认挂接时才保留执行中消息。 */
        val running = copy.active?.takeIf { attachment == LooperMonitor.AttachmentState.ATTACHED }?.let {
            /** 当前消息中的可识别类名。 */
            val names = identify(it.log)
            AnrDispatchRecord("running", offsetUs(it.startNs, copy.capturedNs),
                wallTimeUs = (copy.capturedNs - it.startNs).coerceAtLeast(0) / NS_PER_US,
                count = 1, handler = names.first, callback = names.second)
        }
        return AnrDispatchTimeline(if (reasons.isEmpty()) "ok" else "partial", reasons,
            copy.truncated, copy.capturedAt, records, running)
    }

    /** 关闭记录器并释放全部会话状态；此前复制的快照不受影响。 */
    fun close() {
        lock.lock()
        try {
            closed = true
            history.clear()
            active = null
            group = null
            previousEndNs = null
            lastGapNs = null
            lastDroppedEndNs = null
        } finally {
            lock.unlock()
        }
    }

    /** 结算短消息组，切断当前消息及最近一次结束边界。 */
    private fun interruptCoverage(nowNs: Long) {
        flushGroup()
        active = null
        previousEndNs = null
        lastGapNs = nowNs
    }

    /** 将未结算短消息组写入有界历史。 */
    private fun flushGroup() {
        group?.let(::append)
        group = null
    }

    /** 容量不足时从最早记录淘汰，并记录可能影响观察窗口的终点。 */
    private fun append(entry: Entry) {
        if (history.size == MAX_HISTORY) lastDroppedEndNs = history.removeFirst().endNs
        history.addLast(entry)
    }

    /** 将内部记录转换为以采样点为零的协议字段。 */
    private fun Entry.toRecord(capturedNs: Long): AnrDispatchRecord = AnrDispatchRecord(
        type, offsetUs(startNs, capturedNs), offsetUs(endNs, capturedNs), wallNs / NS_PER_US,
        cpuMs, count, handler, callback,
    )

    /** 以同一微秒坐标系计算偏移，保留记录的时间顺序。 */
    private fun offsetUs(timeNs: Long, capturedNs: Long): Long =
        Math.floorDiv(timeNs, NS_PER_US) - Math.floorDiv(capturedNs, NS_PER_US)

    /** 读取失败时保留缺失状态，不以零替代未知 CPU 耗时。 */
    private fun readCpu(): Long? = try {
        cpuMillis()?.takeIf { it >= 0 }
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }

    /** 从 Looper 开始日志中提取可识别的类名，不保留其他正文。 */
    private fun identify(log: String): Pair<String?, String?> {
        /** Handler 声明中的类名。 */
        val handler = log.substringAfter("Handler (", "").substringBefore(')').takeIf(::isClassName)
        /** 回调对象标识中的类名。 */
        val callback = log.substringAfter("} ", "").substringBefore(':').substringBefore('@').trim()
            .takeIf { it != "null" && isClassName(it) }
        return handler to callback
    }

    /** 只接受有限长度的 Java 类名字符。 */
    private fun isClassName(value: String): Boolean = value.isNotEmpty() && value.length <= MAX_CLASS_CHARS &&
        value.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '$' }

    /** 创建没有虚构记录的不可用快照。 */
    private fun unavailable(reason: String): AnrDispatchTimeline = AnrDispatchTimeline("unavailable", listOf(reason))

    private companion object {
        /** 单调纳秒到微秒的换算比例。 */ const val NS_PER_US = 1_000L
        /** 判定独立长消息的阈值。 */ const val LONG_NS = 200_000_000L
        /** 短消息组累计执行耗时阈值。 */ const val GROUP_NS = 300_000_000L
        /** 单独记录无调度间隔的阈值。 */ const val GAP_NS = 100_000_000L
        /** 采样时向前观察的时间范围。 */ const val WINDOW_NS = 30_000_000_000L
        /** 已完成历史的最大记录数。 */ const val MAX_HISTORY = 100
        /** 临时持有的开始日志上限。 */ const val MAX_LOG_CHARS = 512
        /** 单个消息类名的字符上限。 */ const val MAX_CLASS_CHARS = 256
    }
}
