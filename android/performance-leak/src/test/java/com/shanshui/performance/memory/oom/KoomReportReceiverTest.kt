package com.shanshui.performance.memory.oom

import com.shanshui.performance.memory.leak.LeakReportSink
import com.shanshui.performance.memory.leak.MemoryLeakReportStore
import com.shanshui.performance.memory.leak.persistMemoryLeakReport
import com.shanshui.performance.network.MemoryLeakReportMetadata
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 验证 KOOM 成功回调与 APM 持久队列之间的会话边界。 */
class KoomReportReceiverTest {
    /** 每个测试独立使用临时报告和队列目录。 */
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /** 完整 JSON、共享身份和事件身份原样进入持久队列。 */
    @Test
    fun successPersistsFullJsonAndOriginalIdentity() {
        val root = temporaryFolder.newFolder("queue")
        val original = temporaryFolder.newFile("koom.json")
        val content = "{\"runningInfo\":{\"dumpReason\":\"activity_retained\"},\"gcPaths\":[{\"path\":[\"中文\",\"<root>\"]}]}\n"
        original.writeText(content)
        val store = MemoryLeakReportStore(root)
        val metadata = sampleMetadata("event-original", "session-old", "11111111-1111-4111-8111-111111111111")
        val outcomes = mutableListOf<Boolean>()
        val receiver = KoomReportReceiver(QueueSink(store, metadata), outcomes::add)

        receiver.upload(original, content)

        val restored = MemoryLeakReportStore(root).nextReady(metadata.occurredAt)
        assertNotNull(restored)
        assertArrayEquals(content.toByteArray(), restored!!.reportFile.readBytes())
        assertEquals(metadata, restored.record.metadata)
        assertFalse(original.exists())
        assertEquals(listOf(true), outcomes)
    }

    /** 磁盘写入失败时保留 KOOM 原始文件并报告失败。 */
    @Test
    fun persistenceFailureKeepsOriginalFile() {
        val root = temporaryFolder.newFolder("broken-queue")
        val store = MemoryLeakReportStore(root)
        val events = File(root, "events")
        assertTrue(events.deleteRecursively())
        events.writeText("阻止创建事件目录")
        val original = temporaryFolder.newFile("not-persisted.json")
        original.writeText("{}")
        val outcomes = mutableListOf<Boolean>()
        val receiver = KoomReportReceiver(QueueSink(store, sampleMetadata("event-fail", "session-old", "11111111-1111-4111-8111-111111111111")), outcomes::add)

        receiver.upload(original, "{}")

        assertTrue(original.exists())
        assertEquals(listOf(false), outcomes)
    }

    /** 旧回调始终引用旧 reporter，关闭后的迟到结果不会交给新 reporter。 */
    @Test
    fun lateOldCallbackCannotEnterNewSession() {
        val oldSink = RecordingSink()
        val oldReceiver = KoomReportReceiver(oldSink) { }
        oldSink.close()
        val newSink = RecordingSink()
        val newReceiver = KoomReportReceiver(newSink) { }
        val original = temporaryFolder.newFile("late.json")

        oldReceiver.upload(original, "old")
        assertTrue(oldSink.reports.isEmpty())
        assertTrue(newSink.reports.isEmpty())
        newReceiver.upload(original, "new")
        assertEquals(listOf("new"), newSink.reports)
    }

    /** 创建带固定运行身份的测试报告元数据。 */
    private fun sampleMetadata(eventId: String, sessionId: String, processId: String) = MemoryLeakReportMetadata(
        schemaVersion = 1,
        eventId = eventId,
        occurredAt = 1_780_000_000_000,
        packageName = "com.shanshui.test",
        appVersion = "1.0",
        versionCode = 1,
        anonymousDeviceId = "test-device",
        processName = "com.shanshui.test",
        sessionId = sessionId,
        processId = processId,
        buildId = "test-build",
        environment = "debug",
        channel = "test",
    )

    /** 使用真实持久队列执行报告写入。 */
    private class QueueSink(
        private val store: MemoryLeakReportStore,
        private val metadata: MemoryLeakReportMetadata,
    ) : LeakReportSink {
        /** 交给生产使用的持久化函数。 */
        override fun enqueueReport(file: File, content: String): Boolean =
            persistMemoryLeakReport(store, metadata, file, content) { }

        /** 此测试没有额外后台资源。 */
        override fun close() = Unit
    }

    /** 记录接收内容并在关闭后拒绝迟到结果。 */
    private class RecordingSink : LeakReportSink {
        /** 已接收的完整报告。 */
        val reports = mutableListOf<String>()
        /** 当前会话是否关闭。 */
        private var closed = false

        /** 仅打开状态允许写入。 */
        override fun enqueueReport(file: File, content: String): Boolean {
            if (closed) return false
            reports.add(content)
            return true
        }

        /** 关闭本次报告接收。 */
        override fun close() { closed = true }
    }
}
