package com.shanshui.performance.memory.leak

import com.shanshui.performance.network.LeakNetworkClientFactory
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 使用迁移前队列格式的固定样本验证身份、重试和真实 multipart 请求。 */
class LegacyMemoryLeakMigrationTest {
    /** 独立的队列和源报告目录。 */
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /** 旧报告在 503 后以原身份重试，duplicate 确认后才被清理。 */
    @Test
    fun legacyReportRetainsIdentityAcrossRetryAndDuplicate() = runBlocking {
        val root = temporaryFolder.newFolder("legacy-queue")
        val eventDirectory = File(root, "events/$EVENT_ID").apply { mkdirs() }
        val reportBytes = fixture("report.json")
        File(eventDirectory, "record.json").writeBytes(fixture("record.json"))
        File(eventDirectory, "report.json").writeBytes(reportBytes)
        val server = MockWebServer()
        server.start()
        val session = TransportSession.create(NetworkConfig(server.url("/").toString(), "synthetic-key"))
        val factory = LeakNetworkClientFactory.create(session)
        var now = ORIGINAL_TIME + 1_000L
        try {
            val restored = MemoryLeakReportStore(root)
            val initial = restored.nextReady(now)
            assertNotNull(initial)
            assertEquals(EVENT_ID, initial!!.record.metadata.eventId)
            assertEquals(SESSION_ID, initial.record.metadata.sessionId)
            assertEquals(PROCESS_ID, initial.record.metadata.processId)
            assertEquals(1, initial.record.attempts)

            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "2"))
            val firstUploader = MemoryLeakReportUploader(
                restored,
                MemoryLeakReportSender { metadata, report ->
                    factory.memoryLeakReportNetworkClient.upload(metadata, report)
                },
                clock = { now },
            )
            assertEquals(1, firstUploader.flush(maxReports = 1).reportsRetried)
            val firstRequest = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertMultipart(firstRequest, reportBytes.toString(Charsets.UTF_8))

            // 重新构造队列和上传器，模拟升级后进程重启。
            val restarted = MemoryLeakReportStore(root)
            assertNull(restarted.nextReady(now))
            now += 2_000L
            val pending = restarted.nextReady(now)!!
            assertEquals(EVENT_ID, pending.record.metadata.eventId)
            assertEquals(2, pending.record.attempts)
            server.enqueue(MockResponse().setResponseCode(200)
                .setBody("""{"eventId":"$EVENT_ID","status":"duplicate"}"""))
            val secondUploader = MemoryLeakReportUploader(
                restarted,
                MemoryLeakReportSender { metadata, report ->
                    factory.memoryLeakReportNetworkClient.upload(metadata, report)
                },
                clock = { now },
            )
            assertEquals(1, secondUploader.flush(maxReports = 1).reportsAcknowledged)
            val secondRequest = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertMultipart(secondRequest, reportBytes.toString(Charsets.UTF_8))
            assertEquals(0, restarted.count())
        } finally {
            factory.close()
            session.close()
            server.shutdown()
        }
    }

    /** 核对真实请求只有 metadata 和 report，并保持认证与原报告正文。 */
    private fun assertMultipart(request: okhttp3.mockwebserver.RecordedRequest, report: String) {
        assertEquals("POST", request.method)
        assertEquals("/ingest/v1/memory-reports", request.path)
        assertEquals("synthetic-key", request.getHeader("X-App-Key"))
        assertNull(request.getHeader("Content-Encoding"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = request.body.readUtf8()
        val parts = Regex("name=\"([^\"]+)\"; filename=\"[^\"]+\"")
            .findAll(body).map { it.groupValues[1] }.toList()
        assertEquals(listOf("metadata", "report"), parts)
        assertTrue(body.contains("\"eventId\":\"$EVENT_ID\""))
        assertTrue(body.contains("\"sessionId\":\"$SESSION_ID\""))
        assertTrue(body.contains("\"processId\":\"$PROCESS_ID\""))
        assertTrue(body.contains(report))
        assertFalse(body.contains("name=\"hprof\""))
    }

    /** 读取迁移前持久化格式的固定样本。 */
    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("legacy-memory-leak/$name")).use { it.readBytes() }

    /** 旧队列样本中的固定身份与时间。 */
    private companion object {
        const val EVENT_ID = "22222222-2222-4222-8222-222222222222"
        const val SESSION_ID = "33333333-3333-4333-8333-333333333333"
        const val PROCESS_ID = "11111111-1111-4111-8111-111111111111"
        const val ORIGINAL_TIME = 1_780_000_000_000L
    }
}
