package com.shanshui.performance.anr

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shanshui.performance.LooperMonitor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在真实主线程上验证 CPU 时钟以及高密度消息的采集成本。 */
@RunWith(AndroidJUnit4::class)
class AnrDispatchPerformanceInstrumentedTest {
    /** 保留计算结果，防止受控循环被消除。 */
    @Volatile private var computationSink = 0L

    /** 等待和计算耗时相近时，CPU 耗时应反映实际执行差异。 */
    @Test
    fun waitingAndComputingHaveDifferentCpuTime() {
        /** 两项工作使用同一监听会话和目标 Looper。 */
        val recorder = AnrDispatchRecorder()
        /** 受管句柄用于核对挂接状态并在结束时释放。 */
        val subscription = LooperMonitor.subscribe(Looper.getMainLooper(), recorder)
        /** 工作任务和结束标记使用同一个主线程 Handler。 */
        val handler = Handler(Looper.getMainLooper())
        try {
            awaitMain(handler)
            assertEquals(LooperMonitor.AttachmentState.ATTACHED, subscription.attachmentState)
            /** 等待消息完成后的真实历史记录。 */
            val waiting = recordLongWork(handler, recorder, subscription) { SystemClock.sleep(WORK_MS) }
            /** 相同墙上时间的主动计算记录。 */
            val computing = recordLongWork(handler, recorder, subscription) {
                /** 以单调时间限制计算窗口。 */
                val deadline = SystemClock.elapsedRealtimeNanos() + WORK_MS * 1_000_000
                while (SystemClock.elapsedRealtimeNanos() < deadline) {
                    computationSink = computationSink * 1_664_525 + 1_013_904_223
                }
            }
            assertNotNull(waiting.cpuTimeMs)
            assertNotNull(computing.cpuTimeMs)
            assertTrue(requireNotNull(computing.cpuTimeMs) > requireNotNull(waiting.cpuTimeMs) + 60)
            Log.i(TAG, "work waitWallUs=${waiting.wallTimeUs} waitCpuMs=${waiting.cpuTimeMs} " +
                "computeWallUs=${computing.wallTimeUs} computeCpuMs=${computing.cpuTimeMs}")
        } finally {
            subscription.close()
        }
    }

    /** 比较同样的主线程消息负载，并核对记录数量的硬上限。 */
    @Test
    fun denseMessagesReportOverheadAndBoundedHistory() {
        // 双模式各预热一次，随后交替执行，降低启动和 JIT 对比较的影响。
        runDensity(false)
        runDensity(true)
        repeat(3) { round ->
            /** 同轮无采集基线。 */
            val disabled = runDensity(false)
            /** 同轮启用 ANR 调度采集。 */
            val enabled = runDensity(true)
            Log.i(TAG, "density round=$round count=$MESSAGE_COUNT " +
                "offCpuNs=${disabled.cpuNs} onCpuNs=${enabled.cpuNs} " +
                "offWallNs=${disabled.wallNs} onWallNs=${enabled.wallNs} " +
                "offAllocated=${disabled.allocatedBytes} onAllocated=${enabled.allocatedBytes} " +
                "offHeapBefore=${disabled.heapBefore} offHeapAfter=${disabled.heapAfter} " +
                "onHeapBefore=${enabled.heapBefore} onHeapAfter=${enabled.heapAfter} " +
                "offPssBefore=${disabled.pssBefore} offPssAfter=${disabled.pssAfter} " +
                "onPssBefore=${enabled.pssBefore} onPssAfter=${enabled.pssAfter} " +
                "history=${enabled.historyCount}")
            assertTrue(enabled.historyCount <= 100)
        }
        assertBoundedHistory()
    }

    /** 在测试线程等待一个主线程标记，确保前面的安装或任务已经执行。 */
    private fun awaitMain(handler: Handler) {
        /** 标记完成信号。 */
        val done = CountDownLatch(1)
        assertTrue(handler.post { done.countDown() })
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    /** 投递一条受控长消息，并返回它已经结束后的记录。 */
    private fun recordLongWork(handler: Handler, recorder: AnrDispatchRecorder,
        subscription: LooperMonitor.Subscription, work: () -> Unit): AnrDispatchRecord {
        assertTrue(handler.post { work() })
        awaitMain(handler)
        /** 完整消息已在后续标记开始前入队。 */
        val timeline = recorder.snapshot(subscription.attachmentState)
        return timeline.history.last { it.type == "long_message" }
    }

    /** 一轮高密度测试在主线程区间两端记录 CPU、墙上时间和进程级内存。 */
    private fun runDensity(enabled: Boolean): DensityResult {
        /** 该轮独立记录器，关闭模式不订阅。 */
        val recorder = AnrDispatchRecorder()
        /** 仅启用模式安装真实 Looper 监听。 */
        val subscription = if (enabled) LooperMonitor.subscribe(Looper.getMainLooper(), recorder) else null
        /** 用同一 Handler 投递全部消息。 */
        val handler = Handler(Looper.getMainLooper())
        /** 等待末尾标记。 */
        val done = CountDownLatch(1)
        /** 主线程采集的数据。 */
        val result = AtomicReference<DensityResult>()
        try {
            awaitMain(handler)
            if (subscription != null) assertEquals(LooperMonitor.AttachmentState.ATTACHED, subscription.attachmentState)
            /** 主线程 CPU 起点。 */
            var cpuStart = 0L
            /** 单调时间起点。 */
            var wallStart = 0L
            /** ART 进程累计分配计数起点。 */
            var allocatedStart: Long? = null
            /** Java 堆使用量起点。 */
            var heapStart = 0L
            /** 进程 PSS 起点。 */
            var pssStart = 0L
            /** 重复使用同一个空任务，减少业务任务对象的分配干扰。 */
            val noOp = Runnable { }
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                handler.post {
                    pssStart = Debug.getPss()
                    heapStart = usedHeap()
                    allocatedStart = allocatedBytes()
                    cpuStart = Debug.threadCpuTimeNanos()
                    wallStart = SystemClock.elapsedRealtimeNanos()
                }
                repeat(MESSAGE_COUNT) { handler.post(noOp) }
                handler.post {
                    /** 先读取区间终点，避免内存查询耗时计入消息处理。 */
                    val wall = SystemClock.elapsedRealtimeNanos() - wallStart
                    /** 本轮主线程实际 CPU 耗时。 */
                    val cpu = Debug.threadCpuTimeNanos() - cpuStart
                    /** 本轮结束时的 ART 分配计数。 */
                    val endAllocated = allocatedBytes()
                    /** 本轮结束时的 Java 堆使用量。 */
                    val heap = usedHeap()
                    /** 本轮结束时的进程 PSS。 */
                    val pss = Debug.getPss()
                    /** 启用时快照返回的历史条数。 */
                    val history = subscription?.let { recorder.snapshot(it.attachmentState).history.size } ?: 0
                    result.set(DensityResult(cpu, wall,
                        if (allocatedStart != null && endAllocated != null) endAllocated - allocatedStart!! else null,
                        heapStart, heap, pssStart, pss, history))
                    done.countDown()
                }
            }
            assertTrue(done.await(30, TimeUnit.SECONDS))
            return requireNotNull(result.get())
        } finally {
            subscription?.close()
            awaitMain(handler)
        }
    }

    /** 用受控单调时钟构造超过窗口容量的完整记录，不等待真实时间流逝。 */
    private fun assertBoundedHistory() {
        /** 每条模拟长消息均跨过 200 ms 阈值。 */
        var clockNs = 0L
        /** 固定 CPU 计数使容量验证只依赖消息数量。 */
        val recorder = AnrDispatchRecorder(elapsedNanos = { clockNs }, cpuMillis = { 0L }, wallMillis = { 1L })
        repeat(1_000) {
            /** 当前记录的起点。 */
            val start = clockNs
            recorder.onMessageBegin("dispatch", start)
            clockNs += 201_000_000L
            recorder.onMessageEnd("dispatch", start, clockNs)
        }
        /** 截断状态和返回数量必须同时反映容量淘汰。 */
        val timeline = recorder.snapshot(LooperMonitor.AttachmentState.ATTACHED)
        assertEquals(100, timeline.history.size)
        assertTrue(timeline.truncated)
        Log.i(TAG, "capacity generated=1000 retained=${timeline.history.size} truncated=${timeline.truncated}")
    }

    /** ART 计数为进程级近似值，平台不支持时返回空。 */
    private fun allocatedBytes(): Long? = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()

    /** 读取当前进程 Java 堆占用，可能受垃圾回收影响。 */
    private fun usedHeap(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    /** 单轮的主线程耗时和进程级近似内存指标。 */
    private data class DensityResult(
        /** 主线程 CPU 纳秒。 */ val cpuNs: Long,
        /** 墙上时间纳秒。 */ val wallNs: Long,
        /** ART 进程级累计分配字节增量。 */ val allocatedBytes: Long?,
        /** 开始时 Java 堆使用量。 */ val heapBefore: Long,
        /** 结束时 Java 堆使用量。 */ val heapAfter: Long,
        /** 开始时进程 PSS，单位 KiB。 */ val pssBefore: Long,
        /** 结束时进程 PSS，单位 KiB。 */ val pssAfter: Long,
        /** 快照返回的历史记录数。 */ val historyCount: Int,
    )

    private companion object {
        /** 控制台仅输出性能数字。 */ const val TAG = "AnrTimelineBench"
        /** 控制等待和计算的墙上时间。 */ const val WORK_MS = 350L
        /** 每轮负载包含的主线程消息数。 */ const val MESSAGE_COUNT = 15_000
    }
}
