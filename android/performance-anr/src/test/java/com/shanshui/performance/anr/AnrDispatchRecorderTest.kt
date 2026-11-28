package com.shanshui.performance.anr

import com.shanshui.performance.LooperMonitor.AttachmentState
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 使用可控时钟验证聚合、容量和非阻塞采样。 */
class AnrDispatchRecorderTest {
    /** 当前单调时钟。 */ private var now = 0L
    /** 当前线程 CPU 时钟。 */ private var cpu: Long? = 0L
    /** 被测记录器。 */ private val recorder = AnrDispatchRecorder({ now }, { cpu }, { 1234L })

    /** 生成一条完整消息并推进受控时钟。 */
    private fun message(millis: Long, cpuEnd: Long? = cpu) {
        recorder.onMessageBegin(LOG, now)
        now += millis * MS
        cpu = cpuEnd
        recorder.onMessageEnd("< finished", now - millis * MS, now)
    }

    /** 200 毫秒和 100 毫秒采用包含边界，300 毫秒达到后结算。 */
    @Test fun thresholdBoundariesKeepShortMessagesAndSplitLongGaps() {
        message(200)
        now += 100 * MS
        message(100)
        now += 100 * MS + 1
        message(201)
        val timeline = recorder.snapshot(AttachmentState.ATTACHED)
        assertEquals(listOf("short_group", "dispatch_gap", "long_message"), timeline.history.map { it.type })
        assertEquals(300_000L, timeline.history[0].wallTimeUs)
        assertEquals(400_000L, timeline.history[0].endOffsetUs!! - timeline.history[0].startOffsetUs)
        assertEquals(2, timeline.history[0].count)
        assertEquals(0, timeline.history[1].count)
        assertEquals(201_000L, timeline.history[2].wallTimeUs)
    }

    /** 超出阈值不足一微秒时分类仍依据纳秒，协议耗时保留微秒精度。 */
    @Test fun subMicrosecondExcessKeepsOriginalClassification() {
        message(1)
        now += 100 * MS + 1
        val start = now
        recorder.onMessageBegin(LOG, start)
        now += 200 * MS + 1
        recorder.onMessageEnd("< finished", start, now)
        val records = recorder.snapshot(AttachmentState.ATTACHED).history
        assertEquals(listOf("short_group", "dispatch_gap", "long_message"), records.map { it.type })
        assertEquals(100_000L, records[1].wallTimeUs)
        assertEquals(200_000L, records[2].wallTimeUs)
    }

    /** 长消息独立入队，短消息组的跨度包含短间隔但执行耗时不包含。 */
    @Test fun longMessageDoesNotDuplicatePendingShortGroup() {
        message(60)
        now += 20 * MS
        message(80)
        message(640)
        val records = recorder.snapshot(AttachmentState.ATTACHED).history
        assertEquals(2, records.size)
        assertEquals(140_000L, records[0].wallTimeUs)
        assertEquals(160_000L, records[0].endOffsetUs!! - records[0].startOffsetUs)
        assertEquals(2, records[0].count)
        assertEquals(640_000L, records[1].wallTimeUs)
        assertEquals(1, records[1].count)
        assertEquals("android.os.Handler", records[1].handler)
        assertEquals("com.example.Callback", records[1].callback)
    }

    /** 已实测 CPU 零值和无法读取的值分别保留。 */
    @Test fun cpuZeroAndMissingAreDistinct() {
        message(201, 0)
        message(100, null)
        cpu = 5
        message(200, 6)
        val records = recorder.snapshot(AttachmentState.ATTACHED).history
        assertEquals(0L, records[0].cpuTimeMs)
        assertNull(records[1].cpuTimeMs)
    }

    /** 采样保留未结算组及执行中消息，后续结束不改变已有副本。 */
    @Test fun snapshotCopiesPendingGroupAndRunningMessage() {
        message(60)
        recorder.onMessageBegin(LOG, now)
        now += 25 * MS
        /** 关闭前取得的独立副本。 */
        val captured = recorder.snapshot(AttachmentState.ATTACHED)
        assertEquals(1234L, captured.capturedAt)
        assertEquals(60_000L, captured.history.single().wallTimeUs)
        assertEquals(25_000L, captured.running!!.wallTimeUs)
        assertNull(captured.running!!.endOffsetUs)
        assertNull(captured.running!!.cpuTimeMs)
        recorder.onMessageEnd("< finished", now - 25 * MS, now)
        assertEquals(60_000L, captured.history.single().wallTimeUs)
        assertEquals(85_000L, recorder.snapshot(AttachmentState.ATTACHED).history.single().wallTimeUs)
    }

    /** 容量和时间窗口分别限制历史，执行中消息不占历史容量。 */
    @Test fun historyIsBoundedByCountAndWindow() {
        repeat(102) { message(201) }
        recorder.onMessageBegin(LOG, now)
        val bounded = recorder.snapshot(AttachmentState.ATTACHED)
        assertEquals(100, bounded.history.size)
        assertNotNull(bounded.running)
        assertTrue(bounded.truncated)
        assertTrue(bounded.reasons.contains("record_limit"))
        recorder.onCoverageGap()
        now += 31_000 * MS
        val expired = recorder.snapshot(AttachmentState.ATTACHED)
        assertTrue(expired.history.isEmpty())
        assertFalse(expired.truncated)
    }

    /** 未结算组也占一个历史名额，采样不会修改原有环形记录。 */
    @Test fun pendingGroupCountsTowardSnapshotLimit() {
        repeat(100) { message(201) }
        message(50)
        val timeline = recorder.snapshot(AttachmentState.ATTACHED)
        assertEquals(100, timeline.history.size)
        assertEquals("short_group", timeline.history.last().type)
        assertTrue(timeline.truncated)
        assertEquals(timeline, recorder.snapshot(AttachmentState.ATTACHED))
    }

    /** 与窗口相交的长消息保留真实起点及全部执行耗时。 */
    @Test fun recordCrossingWindowKeepsTrueDuration() {
        message(1_000)
        now += 29_500 * MS
        val record = recorder.snapshot(AttachmentState.ATTACHED).history.single()
        assertEquals(-30_500_000L, record.startOffsetUs)
        assertEquals(1_000_000L, record.wallTimeUs)
    }

    /** 覆盖断点保留之前的组，但不跨断点虚构间隔或当前消息。 */
    @Test fun knownGapCutsPairingAndPreservesHistory() {
        message(60)
        recorder.onMessageBegin(LOG, now)
        now += 1_000 * MS
        recorder.onCoverageGap()
        now += 1_000 * MS
        message(80)
        val timeline = recorder.snapshot(AttachmentState.ATTACHED)
        assertEquals("partial", timeline.status)
        assertEquals(listOf("coverage_gap"), timeline.reasons)
        assertEquals(listOf(60_000L, 80_000L), timeline.history.map { it.wallTimeUs })
        assertNull(timeline.running)
    }

    /** 未挂接和读取竞争返回受控原因，不阻塞采样调用方。 */
    @Test fun unavailableAttachmentAndBusySnapshotAreExplicit() {
        assertEquals(listOf("not_ready"), recorder.snapshot(AttachmentState.PENDING).reasons)
        assertEquals(listOf("printer_unavailable"), recorder.snapshot(AttachmentState.REFLECTION_UNAVAILABLE).reasons)
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocked = AnrDispatchRecorder({ inside.countDown(); release.await(2, TimeUnit.SECONDS); now }, { cpu }, { 1234L })
        val first = AtomicReference<AnrDispatchTimeline>()
        val thread = Thread { first.set(blocked.snapshot(AttachmentState.ATTACHED)) }
        thread.start()
        assertTrue(inside.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("snapshot_busy"), blocked.snapshot(AttachmentState.ATTACHED).reasons)
        release.countDown()
        thread.join(2_000)
        assertEquals("ok", first.get().status)
    }

    /** 外部关闭监听后，先前的未结束消息不能继续冒充执行中状态。 */
    @Test fun closedAttachmentDoesNotInventRunningMessage() {
        message(60)
        recorder.onMessageBegin(LOG, now)
        now += 1_000 * MS
        val timeline = recorder.snapshot(AttachmentState.CLOSED)
        assertEquals("partial", timeline.status)
        assertEquals(60_000L, timeline.history.single().wallTimeUs)
        assertNull(timeline.running)
    }

    /** 关闭后清空历史和运行状态，同时保留已经复制的快照。 */
    @Test fun closeClearsRetainedStateWithoutChangingCapturedSnapshot() {
        message(201)
        message(60)
        recorder.onMessageBegin(LOG, now)
        now += 25 * MS
        val captured = recorder.snapshot(AttachmentState.ATTACHED)

        recorder.close()
        recorder.close()
        assertTrue((retainedField(recorder, "history") as java.util.ArrayDeque<*>).isEmpty())
        assertNull(retainedField(recorder, "group"))
        assertNull(retainedField(recorder, "active"))
        assertNull(retainedField(recorder, "previousEndNs"))
        assertEquals(listOf("interrupted"), recorder.snapshot(AttachmentState.ATTACHED).reasons)
        assertEquals(2, captured.history.size)
        assertEquals(25_000L, captured.running!!.wallTimeUs)
    }

    /** 关闭与已经进入 CPU 读取的回调竞争时，迟到回调不能重新保存消息。 */
    @Test fun callbackAlreadyInFlightCannotRestoreStateAfterClose() {
        /** 控制回调进入 CPU 读取后的暂停点。 */
        val entered = CountDownLatch(1)
        /** 允许已经暂停的回调继续。 */
        val release = CountDownLatch(1)
        /** 可由测试控制 CPU 读取时序的记录器。 */
        val delayed = AnrDispatchRecorder({ 0L }, {
            entered.countDown()
            check(release.await(2, TimeUnit.SECONDS))
            0L
        }, { 1234L })
        /** 模拟注销前已经开始的监听回调。 */
        val thread = Thread { delayed.onMessageBegin(LOG, 0L) }
        thread.start()
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            delayed.close()
        } finally {
            release.countDown()
            thread.join(2_000)
        }
        assertFalse(thread.isAlive)
        assertNull(retainedField(delayed, "active"))
        assertTrue((retainedField(delayed, "history") as java.util.ArrayDeque<*>).isEmpty())
        assertEquals(listOf("interrupted"), delayed.snapshot(AttachmentState.ATTACHED).reasons)
    }

    /** 检查关闭后不再通过记录器持有原消息现场。 */
    private fun retainedField(value: AnrDispatchRecorder, name: String): Any? =
        AnrDispatchRecorder::class.java.getDeclaredField(name).apply { isAccessible = true }.get(value)

    private companion object {
        /** 毫秒换算为纳秒。 */ const val MS = 1_000_000L
        /** 类名可识别的 Looper 开始日志。 */
        const val LOG = ">>>>> Dispatching to Handler (android.os.Handler) {1} com.example.Callback@123: 0"
    }
}
