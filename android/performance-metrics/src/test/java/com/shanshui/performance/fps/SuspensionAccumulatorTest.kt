package com.shanshui.performance.fps

import org.junit.Assert.*
import org.junit.Test

/** 单调时钟、墙钟和确认任务均由测试驱动。 */
class SuspensionAccumulatorTest {
    /** 单调纳秒。 */
    private var time = 0L
    /** UTC 毫秒。 */
    private var wall = 0L
    /** 故意保留被取消的任务模拟旧任务到达。 */
    private val tasks = mutableListOf<() -> Unit>()
    /** 可恢复快照。 */
    private val snapshots = mutableListOf<SuspensionSnapshot>()
    /** 正式封存。 */
    private val sealed = mutableListOf<SuspensionSnapshot>()
    /** 窗口标识。 */
    private val a = Any()
    /** 第二个窗口。 */
    private val b = Any()
    /** 测试观察器。 */
    private val acc = SuspensionAccumulator({ time }, { wall }, { _, task ->
        tasks.add(task);
        { Unit }
    }) { sample, final -> (if (final) sealed else snapshots).add(sample) }

    /** 用毫秒推进两个时钟。 */
    private fun tick(ms: Long) {
        time += ms * 1_000_000
        wall += ms
    }

    /** 严格阈值、首帧、异常、静止和饱和。 */
    @Test fun threshold() {
        acc.attach(a, 1)
        acc.frame(a, 1, 500_000_000, true)
        listOf(-1L, 0, 199_000_000, 200_000_000, 200_000_001, 350_000_000).forEach {
            acc.frame(a, 1, it, false)
        }
        tick(60000)
        acc.close()
        assertEquals(550000001L, sealed.single().rawNs)
        assertEquals(550L, sealed.single().durationMs)
        assertEquals(60000L, sealed.single().foregroundMs)
        assertEquals(2, sealed.single().count)
        assertEquals(Int.MAX_VALUE, SuspensionAccumulator.nextCount(Int.MAX_VALUE))
    }

    /** 旧监听排队的 500 毫秒帧不进入新场景，失败的重注册不延长覆盖。 */
    @Test fun sceneGeneration() {
        acc.attach(a, 1)
        tick(200)
        acc.detach(a, 1)
        tick(100)
        acc.attach(a, 2)
        val fps = FpsFrameAccumulator("new", refreshRateHz = 90.0) // 新场景桶。
        /** 同一校验结果驱动两种统计。 */
        fun deliver(token: Long, ns: Long, running: Boolean = true) {
            if (!isCurrentFrame(running, 2, token, true)) return
            acc.frame(a, token, ns, false)
            fps.addFrame(ns, wall)
        }
        deliver(1, 500_000_000)
        deliver(2, 350_000_000)
        tick(400)
        acc.detach(a, 2)
        // 新监听未注册成功，既不重新 attach 也不接受旧帧。
        deliver(2, 500_000_000, false)
        tick(500)
        acc.close()
        assertFalse(isCurrentFrame(true, 2, 2, false))
        assertEquals(350_000_000L, fps.snapshot()!!.totalFrameDurationNs)
        assertEquals(1L, fps.snapshot()!!.uiRefreshFrameCount)
        assertEquals(350L, sealed.single().durationMs)
        assertEquals(600L, sealed.single().foregroundMs)
        assertEquals(1, sealed.single().count)
        listOf(60.0, 90.0, 120.0).forEach { hz ->
            val fullSpeed = FpsFrameAccumulator("full", refreshRateHz = hz) // 满速刷新。
            repeat(hz.toInt()) { fullSpeed.addFrame(1, wall) }
            assertEquals(60.0, fullSpeed.snapshot()!!.normalizedFps60!!, 0.0001)
        }
    }

    /** 双窗口交叠只贡献一次覆盖。 */
    @Test fun union() {
        acc.attach(a, 1)
        tick(500)
        acc.attach(b, 1)
        acc.frame(a, 1, 400000000, false)
        acc.frame(b, 1, 300000000, false)
        tick(500)
        acc.detach(a, 1)
        tick(500)
        acc.close()
        assertEquals(1500L, sealed.single().foregroundMs)
        assertEquals(700L, sealed.single().durationMs)
        assertEquals(2, sealed.single().count)
    }

    /** 跳转不提前封顶，同一窗口换代不接受旧帧。 */
    @Test fun transition() {
        acc.start(a)
        acc.attach(a, 1)
        tick(300)
        acc.frame(a, 1, 500000000, false)
        acc.detach(a, 1)
        acc.detach(a, 1)
        acc.start(b)
        acc.stop(a)
        tick(80)
        acc.attach(b, 2)
        acc.frame(a, 1, 500000000, false)
        acc.frame(b, 1, 500000000, false)
        repeat(100000) { acc.frame(b, 2, 10000000, false) }
        tick(1200)
        acc.detach(b, 2)
        acc.stop(b)
        acc.stop(b)
        assertTrue(sealed.isEmpty())
        tick(700)
        tasks.single()()
        acc.close()
        assertEquals(1500L, sealed.single().foregroundMs)
        assertEquals(500L, sealed.single().durationMs)
        assertEquals(1, sealed.single().count)
    }

    /** 未满 700 毫秒继续旧段，任务晚执行先封存。 */
    @Test fun delayedStop() {
        for (delay in listOf(300L, 500L, 700L)) {
            acc.start(a)
            acc.attach(a, 1)
            tick(100)
            acc.detach(a, 1)
            acc.stop(a)
            tick(delay)
            tasks.first()()
        }
        acc.start(b)
        acc.attach(b, 2)
        tasks.last()()
        tick(200)
        acc.close()
        assertEquals(listOf(300L, 200L), sealed.map { it.foregroundMs })
        assertEquals(1, snapshots.map { it.eventId }.distinct().size)
    }

    /** 回调整体进入接收日，静止覆盖可独立跨日。 */
    @Test fun midnight() {
        wall = 86399000
        acc.attach(a, 1)
        tick(1000)
        acc.frame(a, 1, 350000000, false)
        tick(1000)
        acc.snapshot()
        tick(86399000)
        acc.frame(a, 1, 350000000, false)
        tick(300)
        acc.close()
        assertEquals(listOf(1000L, 1000L), listOf(sealed.first().foregroundMs, snapshots.single().foregroundMs))
        assertEquals(listOf(0L, 350L, 300L), sealed.map { it.durationMs })
        assertEquals(listOf(0, 1, 1), sealed.map { it.count })
        assertEquals(3, sealed.map { it.eventId }.distinct().size)
    }

    /** 同日回拨不能绕过单段上限。 */
    @Test fun dayLimit() {
        acc.attach(a, 1)
        tick(86399900)
        acc.snapshot()
        wall = 0
        acc.snapshot()
        tick(100)
        acc.frame(a, 1, 350000000, false)
        tick(300)
        acc.close()
        assertEquals(listOf(86400000L, 300L), sealed.map { it.foregroundMs })
        assertEquals(listOf(0, 1), sealed.map { it.count })
        assertNotEquals(sealed.first().eventId, sealed.last().eventId)
    }

    /** 大跨度改时、回拨和亚毫秒片段。 */
    @Test fun wallChanges() {
        acc.attach(a, 1)
        tick(5000)
        wall += 86400000
        acc.snapshot()
        tick(5000)
        wall = 86390000
        acc.snapshot()
        time += 999999
        acc.close()
        assertEquals(listOf(5000L, 5000L), sealed.map { it.foregroundMs })
    }

    /** 等待期间跨日和关闭不得重复封存。 */
    @Test fun waitingAcrossMidnight() {
        wall = 86399500
        acc.start(a)
        acc.attach(a, 1)
        tick(200)
        acc.detach(a, 1)
        acc.stop(a)
        tick(400)
        acc.snapshot()
        acc.close()
        tasks.single()()
        assertEquals(200L, sealed.single().foregroundMs)
    }
}
