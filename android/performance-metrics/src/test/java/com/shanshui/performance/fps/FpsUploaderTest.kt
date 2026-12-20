package com.shanshui.performance.fps

import com.shanshui.performance.identity.RuntimeIdentity
import com.shanshui.performance.network.FpsBatchResponse
import com.shanshui.performance.network.FpsBatchRequest
import com.shanshui.performance.network.FpsBatchError
import com.shanshui.performance.network.SuspensionPayload
import com.shanshui.performance.metrics.FpsConfig
import com.shanshui.performance.network.FrameSceneSummaryPayload
import com.shanshui.performance.network.FpsMetricEvent
import com.shanshui.performance.network.NetworkResult
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** FPS 批次响应确认和不完整响应保留测试。 */
class FpsUploaderTest {
    /** 测试使用的稳定进程身份。 */
    private val testIdentity = RuntimeIdentity(
        sessionId = "11111111-1111-4111-8111-111111111111",
        processId = "22222222-2222-4222-8222-222222222222",
    )

    /** 验证 duplicate 与 accepted 一样可以删除本地事件。 */
    @Test
    fun duplicateResponseAcknowledgesEvent() = runBlocking {
        val root = Files.createTempDirectory("fps-uploader-test")
        try {
            val store = createStore(root)
            store.startSession(testIdentity)
            store.merge(summary())
            store.sealCurrent()
            val uploader = FpsUploader(
                store = store,
                sender = FpsBatchSender {
                    NetworkResult.Success(
                        FpsBatchResponse(
                            requestId = it.requestId,
                            accepted = 0, rejected = 0, duplicate = 1,
                        ),
                        200,
                    )
                },
                config = com.shanshui.performance.metrics.FpsConfig(),
            )

            uploader.flush()

            assertEquals(0, store.count())
        } finally {
            deleteRecursively(root)
        }
    }

    /** 验证响应计数不完整时保留事件，等待后续重试而不是误删。 */
    @Test
    fun invalidResponseCountKeepsEvent() = runBlocking {
        val root = Files.createTempDirectory("fps-uploader-invalid-test")
        try {
            val store = createStore(root)
            store.startSession(testIdentity)
            store.merge(summary())
            store.sealCurrent()
            val uploader = FpsUploader(
                store = store,
                sender = FpsBatchSender {
                    NetworkResult.Success(FpsBatchResponse(requestId = it.requestId), 200)
                },
                config = com.shanshui.performance.metrics.FpsConfig(),
                clock = { 1_000L },
            )

            uploader.flush()

            assertEquals(1, store.count())
        } finally {
            deleteRecursively(root)
        }
    }

    /** 压缩准备错误沿用网络保留路径，413/415 仍按领域永久错误处理。 */
    @Test fun gzipFailuresKeepExistingQueuePolicy() = runBlocking {
        for (status in listOf(0, 503, 413, 415)) {
            /** 本次可观察到的网络或协议错误。 */
            val failure = if (status == 0) NetworkResult.NetworkError(java.io.IOException("gzip_prepare"))
                else NetworkResult.HttpError(status, null, status == 503)
            val root = java.nio.file.Files.createTempDirectory("gzip-retry")
            try {
            val store = createStore(root)
                store.startSession(testIdentity)
                store.merge(summary())
                store.sealCurrent()
                val runner = FpsUploader(store = store, sender = FpsBatchSender { failure },
                    config = com.shanshui.performance.metrics.FpsConfig(), clock = { 1_000L })
            runner.flush()
            assertEquals(if (status == 0 || status == 503) 1 else 0, store.count())
            } finally { deleteRecursively(root) }
        }
    }

    /** 构造真实混合队列，固定编号和创建顺序以对应后端回执。 */
    private fun mixed(root: Path, extra: Boolean = false): FpsEventStore {
        val store = createStore(root)
        store.startSession(testIdentity)
        store.merge(summary())
        store.sealCurrent()
        val base = store.peekBatch(1).single().record.event
        for ((index, id) in (if (extra) listOf("render", "third") else listOf("render")).withIndex()) {
            val sample = SuspensionSnapshot(id, 1000, index + 1L, 1000000000, 350000000, 1)
            store.persistSuspension(sample, base.copy(eventId = id, eventType = "foreground_suspension_summary",
                frameSceneSummary = null, foregroundSuspensionSummary = SuspensionPayload(1000, 350, 1)), true)
        }
        return store
    }

    /** 真实隔离后端返回两条永久错误，拒绝计数仍为一个。 */
    @Test fun groupsBackendReceipt() = runBlocking {
        val root = Files.createTempDirectory("backend-errors")
        try {
            val store = mixed(root)
            val response = requireNotNull(javaClass.getResource("/render-batch-errors.json")).readText()
            val report = FpsUploader(store, FpsBatchSender {
                NetworkResult.Success(com.google.gson.Gson().fromJson(response, FpsBatchResponse::class.java), 200)
            }, FpsConfig(), requestIdGenerator = { "mixed" }).flush()
            assertEquals(1, report.eventsAcknowledged)
            assertEquals(1, report.eventsDeadLettered)
            assertEquals(0, store.count())
            assertEquals(1, root.resolve("dead-letter").toFile().list()!!.size)
        } finally { deleteRecursively(root) }
    }

    /** 直接解码缺失或显式为空的必填字段，不能默认确认或隔离任何一项。 */
    @Test fun incompleteJsonKeepsBatch() = runBlocking {
        val gson = com.google.gson.Gson() // 与传输层使用相同的反序列化规则。
        for (field in listOf("accepted", "duplicate", "rejected", "retryable")) {
            // 字符串不能被 Gson 自动转换为永久拒绝。
            val invalidValues = mutableListOf<com.google.gson.JsonElement?>(null, com.google.gson.JsonNull.INSTANCE)
            if (field == "retryable") invalidValues.add(com.google.gson.JsonPrimitive("unknown"))
            for (invalid in invalidValues) {
                val root = Files.createTempDirectory("missing-receipt") // 每个回执独立队列。
                try {
                    val store = mixed(root) // 缺失的计数原本为零，总和仍然合法。
                    // 从合法回执移除或替换一个字段。
                    val json = gson.toJsonTree(FpsBatchResponse("mixed", 1, 1, 0,
                        errors = listOf(FpsBatchError(1, "render", retryable = false)))).asJsonObject
                    if (field == "accepted") { json.addProperty("duplicate", 1); json.addProperty("accepted", 0) }
                    if (field == "rejected") { json.addProperty("accepted", 2); json.remove("errors") }
                    // 重试标志位于事件级错误内。
                    val target = if (field == "retryable") json.getAsJsonArray("errors")[0].asJsonObject else json
                    if (invalid == null) target.remove(field) else target.add(field, invalid)
                    // 回执解析后仍须保留两项。
                    val report = FpsUploader(store, FpsBatchSender {
                        NetworkResult.Success(gson.fromJson(json, FpsBatchResponse::class.java), 200)
                    }, FpsConfig(), requestIdGenerator = { "mixed" }).flush()
                    assertEquals(2, report.eventsRetried)
                    assertEquals(2, store.count())
                    assertEquals(0, report.eventsDeadLettered)
                } finally { deleteRecursively(root) }
            }
        }
    }

    /** 一项有多个错误时，组内矛盾和索引不一致必须保留整批。 */
    @Test fun rejectsAmbiguousReceipts() = runBlocking {
        val first = FpsBatchError(1, "render", retryable = true)
        val valid = FpsBatchResponse("mixed", accepted = 1, rejected = 1, duplicate = 0, errors = listOf(first))
        for (response in listOf(valid.copy(requestId = null), valid.copy(requestId = "other"),
            valid.copy(accepted = 2), valid.copy(rejected = 2, accepted = 0),
            valid.copy(errors = listOf(first, first.copy(retryable = false))),
            valid.copy(errors = listOf(first.copy(index = 4))), valid.copy(errors = listOf(first.copy(index = 0))),
            valid.copy(errors = listOf(first.copy(index = null, eventId = null))),
            valid.copy(errors = listOf(first.copy(index = null, eventId = "missing"))))) {
            val root = Files.createTempDirectory("invalid-errors")
            try {
                val store = mixed(root)
                val report = FpsUploader(store, FpsBatchSender { NetworkResult.Success(response, 200) },
                    FpsConfig(), requestIdGenerator = { "mixed" }).flush()
                assertEquals(2, report.eventsRetried)
                assertEquals(2, store.count())
                assertEquals(0, report.eventsDeadLettered)
            } finally { deleteRecursively(root) }
        }
    }

    /** 乱序分组后每个位置只变更一次，重复确认的 FPS 不重发。 */
    @Test fun retriesOnlyUnconfirmed() = runBlocking {
        val root = Files.createTempDirectory("retry-errors")
        try {
            val store = mixed(root, true)
            val requests = mutableListOf<FpsBatchRequest>()
            val logs = mutableListOf<String>()
            val uploader = FpsUploader(store, FpsBatchSender {
                requests.add(it)
                val retry = FpsBatchError(eventId = "render", retryable = true)
                val permanent = FpsBatchError(2, "third", retryable = false)
                NetworkResult.Success(if (requests.size == 1)
                    FpsBatchResponse(it.requestId, accepted = 0, duplicate = 1, rejected = 2, retryAfterSeconds = 0,
                        errors = listOf(permanent, retry, retry.copy(index = 1), permanent))
                    else FpsBatchResponse(it.requestId, accepted = 0, rejected = 0, duplicate = 1), 200)
            }, FpsConfig(), logger = { logs.add(it()) })
            val report = uploader.flush()
            assertEquals(1, report.eventsRetried)
            assertEquals(1, report.eventsDeadLettered)
            assertEquals(1, report.eventsAcknowledged)
            uploader.flush()
            assertEquals(requests.first().events[1], requests.last().events.single())
            assertEquals(0, store.count())
            assertEquals(false, logs.any { it.contains("device") || it.contains("old-build") || it.contains("render") })
        } finally { deleteRecursively(root) }
    }

    /** 超时和整批 503 后仍发送完整原批次，回执合法后再删除。 */
    @Test fun resendsFrozenBatch() = runBlocking {
        val root = Files.createTempDirectory("retry-all")
        try {
            val store = mixed(root)
            val calls = mutableListOf<FpsBatchRequest>()
            var now = System.currentTimeMillis()
            val uploader = FpsUploader(store, FpsBatchSender {
                calls.add(it)
                when (calls.size) {
                    1 -> NetworkResult.NetworkError(java.net.SocketTimeoutException())
                    2 -> NetworkResult.HttpError(503, null, true)
                    else -> NetworkResult.Success(FpsBatchResponse(it.requestId, accepted = 0, rejected = 0, duplicate = 2), 200)
                }
            }, FpsConfig(), clock = { now })
            repeat(3) { uploader.flush(); now += 120000 }
            assertEquals(3, calls.size)
            assertEquals(1, calls.map { it.events }.distinct().size)
            assertEquals(0, store.count())
        } finally { deleteRecursively(root) }
    }

    /** 经真实自建网络和单层 gzip，第一次部分确认，第二次仅重试冻结的挂起项。 */
    @Test fun gzipRetryDoesNotResendFps() = runBlocking {
        val root = Files.createTempDirectory("gzip-segment")
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        val session = com.shanshui.performance.network.TransportSession.create(
            com.shanshui.performance.network.NetworkConfig(server.url("/").toString(), "test"))
        try {
            val store = mixed(root)
            val client = com.shanshui.performance.network.MetricsNetworkClientFactory.create(session).fpsNetworkClient
            val uploader = FpsUploader(store, client.asFpsBatchSender(), FpsConfig(), requestIdGenerator = { "mixed" })
            val error = FpsBatchError(1, "render", retryable = true)
            val gson = com.google.gson.Gson()
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(gson.toJson(FpsBatchResponse(
                "mixed", accepted = 1, rejected = 1, duplicate = 0, retryAfterSeconds = 0, errors = listOf(error, error)))))
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(gson.toJson(FpsBatchResponse("mixed", accepted = 0, rejected = 0, duplicate = 1))))
            assertEquals(1, uploader.flush().eventsRetried)
            assertEquals(1, uploader.flush().eventsAcknowledged)
            val requests = List(2) {
                val wire = server.takeRequest()
                assertEquals("gzip", wire.getHeader("Content-Encoding"))
                val body = java.util.zip.GZIPInputStream(wire.body.inputStream()).reader().use { it.readText() }
                gson.fromJson(body, FpsBatchRequest::class.java)
            }
            assertEquals(2, requests.first().events.size)
            assertEquals(requests.first().events.last(), requests.last().events.single())
            assertEquals(0, store.count())
        } finally {
            session.close()
            server.shutdown()
            deleteRecursively(root)
        }
    }

    /** 高压缩比事件也必须在 gzip 前按原始字节预算拆批。 */
    @Test fun splitsBeforeCompression() = runBlocking {
        val root = Files.createTempDirectory("budget-segment")
        try {
            val store = mixed(root)
            val gson = com.google.gson.Gson()
            for (item in store.peekBatch(2)) {
                val event = item.record.event.copy(deviceModel = "x".repeat(9000))
                item.file.writeText(gson.toJson(item.record.copy(event = event)))
            }
            val uploader = FpsUploader(store, FpsBatchSender {
                assertEquals(1, it.events.size)
                NetworkResult.Success(FpsBatchResponse(it.requestId, accepted = 1, duplicate = 0, rejected = 0), 200)
            }, FpsConfig(maxBatchBytes = 16384))
            assertEquals(2, uploader.flush().batchesSent)
            assertEquals(0, store.count())
        } finally { deleteRecursively(root) }
    }

    /** 同一编号出现在请求两处时，只有编号无法唯一定位。 */
    @Test fun idOnlyRequiresUniquePosition() {
        val root = Files.createTempDirectory("ambiguous")
        try {
            val event = mixed(root).peekBatch(2).first().record.event
            assertEquals(null, resolveMetricError(FpsBatchError(eventId = event.eventId), listOf(event, event)))
            assertEquals(1, resolveMetricError(FpsBatchError(index = 1, eventId = event.eventId), listOf(event, event)))
        } finally { deleteRecursively(root) }
    }

    /** 创建测试用 FPS 存储和最小协议载荷。 */
    private fun createStore(root: Path): FpsEventStore {
        return FpsEventStore(
            root = root.toFile(),
            idGenerator = { "fps" },
            eventBuilder = { aggregate ->
                FpsMetricEvent(
                    schemaVersion = 2,
                    eventId = aggregate.eventId,
                    eventType = "frame_scene_summary",
                    occurredAt = aggregate.occurredAtMillis,
                    sessionId = aggregate.sessionId,
                    processId = aggregate.processId.orEmpty(),
                    anonymousDeviceId = "device",
                    packageName = "com.shanshui.test",
                    appVersion = "1.0",
                    versionCode = 1,
                    buildId = "build",
                    environment = "test",
                    channel = "unit",
                    osVersion = "test",
                    deviceModel = "test",
                    frameSceneSummary = FrameSceneSummaryPayload(
                        scene = aggregate.scene,
                        algorithmVersion = aggregate.algorithmVersion,
                        activeDurationMs = 17L,
                        uiRefreshFrameCount = aggregate.uiRefreshFrameCount,
                        refreshRateHz = aggregate.refreshRateHz,
                        normalizedFps60 = 60.0,
                    ),
                )
            },
            diskQuotaBytes = 2L * 1024L * 1024L,
            eventTtlMillis = 7L * 24L * 60L * 60L * 1_000L,
        )
    }

    /** 创建一条最小合法 FPS 统计快照。 */
    private fun summary(): FpsWindowSummary {
        return FpsWindowSummary(
            scene = "home",
            algorithmVersion = "fps-v1",
            refreshRateHz = 60.0,
            activeDurationNs = 16_666_666L,
            uiRefreshFrameCount = 1L,
            totalFrameDurationNs = 16_666_666L,
            maxFrameDurationNs = 16_666_666L,
            callbackDropCount = 0L,
            firstSampleAtMillis = 1_000L,
            lastSampleAtMillis = 1_000L,
        )
    }

    /** 递归删除测试创建的临时队列目录。 */
    private fun deleteRecursively(root: Path) {
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}
