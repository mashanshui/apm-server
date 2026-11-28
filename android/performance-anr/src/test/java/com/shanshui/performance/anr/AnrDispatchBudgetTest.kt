package com.shanshui.performance.anr

import com.google.gson.GsonBuilder
import com.shanshui.performance.network.CrashProcess
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** 验证调度分区和整个 ANR 事件的真实 JSON 字节预算。 */
class AnrDispatchBudgetTest {
    /** 使用与上传一致的 JSON 编码方式。 */
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    /** 多字节和转义标识超出分区预算时，保留最新历史与执行中消息。 */
    @Test
    fun removesOldestHistoryAndSanitizesIdentifiers() {
        /** 可触发 UTF-8 和 JSON 转义的输入，同时包含受控敏感标记。 */
        val identifier = "中\"\\".repeat(45) + " apm_ak_secretvalue"
        val input = timeline(identifier)
        val bounded = AnrDispatchBudget.sanitizeAndFit(input)
        val json = gson.toJson(bounded)
        assertTrue(json.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
        assertFalse(json.contains("apm_ak_secretvalue"))
        assertEquals("partial", bounded.status)
        assertTrue(bounded.truncated)
        assertTrue(bounded.reasons.contains("size_limit"))
        assertTrue(bounded.history.size < input.history.size)
        assertEquals(input.history.last().startOffsetUs, bounded.history.last().startOffsetUs)
        assertEquals(input.running?.startOffsetUs, bounded.running?.startOffsetUs)
    }

    /** 通用分区收缩后仍超预算时，继续裁剪最早调度历史并保留核心事件。 */
    @Test
    fun eventBudgetTrimsTimelineAfterDiagnostics() {
        val id = UUID.randomUUID().toString()
        val identity = AnrReportIdentity("device", UUID.randomUUID().toString(), UUID.randomUUID().toString(),
            "com.example.app", "1", 1, "build", "test", "test")
        val timeline = AnrDispatchBudget.sanitizeAndFit(timeline("中".repeat(35)))
        val report = AnrReport(id, 1, AnrReportType.SIGNAL_ANR, identity, captureId = id,
            javaStack = "s".repeat(24 * 1024), message = "m".repeat(4 * 1024),
            cgroup = "c".repeat(4 * 1024), dispatchTimeline = timeline)
        val record = AnrCaptureRecord(report, "target", "35", "model",
            info = AnrTextPartition("ok", text = "i".repeat(8 * 1024)),
            trace = AnrTextPartition("ok", text = "t".repeat(96 * 1024), source = "art_first_write"),
            diagnostics = AnrDiagnostics(process = CrashProcess("ok", name = "p".repeat(95 * 1024))))
        val event = AnrEventFactory().freeze(record, "timeout")
        assertTrue(gson.toJson(event).toByteArray(Charsets.UTF_8).size <= 240 * 1024)
        assertEquals(id, event.eventId)
        assertTrue(event.anr.mainThreadStack!!.isNotEmpty())
        assertNotNull(event.anr.dispatchTimeline?.running)
        assertTrue(event.anr.dispatchTimeline!!.history.size < timeline.history.size)
        assertTrue(event.anr.dispatchTimeline!!.reasons.contains("size_limit"))
    }

    /** 构造有 100 条历史和一条执行中消息的调度分区。 */
    private fun timeline(identifier: String): AnrDispatchTimeline {
        val history = (0 until 100).map { index ->
            val start = -30_000_000L + index * 250_000L
            AnrDispatchRecord("long_message", start, start + 220_000, 220_000, 0, 1,
                handler = identifier, callback = identifier)
        }
        return AnrDispatchTimeline("ok", capturedAt = 1234, history = history,
            running = AnrDispatchRecord("running", -1_000_000, wallTimeUs = 1_000_000, count = 1,
                handler = "com.example.Running"))
    }
}
