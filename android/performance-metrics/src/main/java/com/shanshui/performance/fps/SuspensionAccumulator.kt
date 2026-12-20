package com.shanshui.performance.fps

import java.util.UUID

/** 每段冻结的原始计数，快照不提前封顶。 */
internal data class SuspensionSnapshot(
    /** 本段稳定编号。 */ val eventId: String,
    /** 首次有效覆盖时间。 */ val occurredAt: Long,
    /** 进程内提交代次。 */ val revision: Long,
    /** 窗口覆盖并集。 */ val foregroundNs: Long,
    /** 完整慢帧累计。 */ val rawNs: Long,
    /** 慢帧数。 */ val count: Int,
) {
    /** 最终前台毫秒数。 */
    val foregroundMs get() = foregroundNs / 1_000_000L
    /** 仅在封存时使用截断值。 */
    val durationMs get() = minOf(rawNs, foregroundNs) / 1_000_000L
}

/** 只在短锁内推进时钟并投递不可变快照，投递函数不能同步访问磁盘。 */
internal class SuspensionAccumulator(
    /** 单调经过时间，排除深度休眠。 */
    private val nano: () -> Long = System::nanoTime,
    /** 日期锚点。 */
    private val wall: () -> Long = System::currentTimeMillis,
    /** 后台任务调度，返回取消函数。 */
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    /** 第二参数标记是否最终封存。 */
    private val submit: (SuspensionSnapshot, Boolean) -> Unit,
) {
    /** 有效监听及其代次。 */
    private val windows = java.util.IdentityHashMap<Any, Long>()
    /** 已启动但不一定正在绘制的页面。 */
    private val started = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    /** 上次单调时间。 */
    private var previous = nano()
    /** 上次日期时间。 */
    private var anchor = wall()
    /** 首次进入有效覆盖的时间。 */
    private var start = anchor
    /** 没有覆盖时不分配编号。 */
    private var id: String? = null
    /** 前台累计纳秒。 */
    private var foreground = 0L
    /** 未封顶慢帧纳秒。 */
    private var raw = 0L
    /** 慢帧计数。 */
    private var count = 0
    /** 串行提交顺序。 */
    private var revision = 0L
    /** 过期确认任务隔离。 */
    private var generation = 0L
    /** 最后一个页面停止的单调时间。 */
    private var stoppedAt: Long? = null
    /** 当前待取消任务。 */
    private var cancel: (() -> Unit)? = null
    /** 拒绝关闭后的任务。 */
    private var closed = false

    /** 新监听注册成功后才恢复计时。 */
    @Synchronized fun attach(window: Any, token: Long) {
        if (closed) return
        advance()
        windows[window] = token
        begin(anchor)
    }

    /** 撤销覆盖但不提前封顶。 */
    @Synchronized fun detach(window: Any, token: Long) {
        if (closed || windows[window] != token) return
        advance()
        windows.remove(window)
    }

    /** 接收完整 TOTAL_DURATION，不使用回调间隔补帧。 */
    @Synchronized fun frame(window: Any, token: Long, duration: Long, firstDraw: Boolean) {
        if (closed || windows[window] != token) return
        advance()
        if (firstDraw || duration <= 200_000_000L) return
        raw += minOf(duration, Long.MAX_VALUE - raw)
        count = nextCount(count)
    }

    /** 调度器繁忙时，重新启动也要结算已经到期的上一段。 */
    @Synchronized fun start(activity: Any) {
        if (closed || !started.add(activity)) return
        advance()
        stoppedAt?.let { if (previous - it >= WAIT) seal() }
        cancelConfirmation()
    }

    /** 集合归零只安排一次快照和确认。 */
    @Synchronized fun stop(activity: Any) {
        if (closed || !started.remove(activity) || started.isNotEmpty()) return
        snapshot()
        stoppedAt = previous
        val token = ++generation // 隔离下一次停止。
        cancel = schedule(WAIT) { confirm(token) }
    }

    /** 早到则重排，晚到或取消后以代次和集合为准。 */
    @Synchronized private fun confirm(token: Long) {
        if (closed || token != generation || started.isNotEmpty()) return
        val stopped = stoppedAt ?: return // 已由前台恢复处理。
        advance()
        val remaining = WAIT - (previous - stopped) // 防止调度器提前唤醒。
        if (remaining > 0) {
            cancel = schedule(remaining) { confirm(token) }
            return
        }
        cancelConfirmation()
        seal()
    }

    /** 使已出队但尚未获得锁的旧任务失效。 */
    private fun cancelConfirmation() {
        generation++
        stoppedAt = null
        cancel?.invoke()
        cancel = null
    }

    /** 无绘制时也推进时间。 */
    @Synchronized fun snapshot() {
        if (closed) return
        advance()
        publish(false)
    }

    /** 停止后仅结算一次。 */
    @Synchronized fun close() {
        if (closed) return
        advance()
        closed = true
        cancelConfirmation()
        windows.clear()
        started.clear()
        seal()
    }

    /** 墙钟仅决定日期，绝不补加经过时间。 */
    private fun advance() {
        val current = nano() // 同一观察点只读一次。
        val now = wall() // UTC 时间戳。
        val delta = (current - previous).coerceAtLeast(0L) // 单调差值。
        val day = Math.floorDiv(anchor, DAY_MS) // 旧 UTC 日期。
        val newDay = Math.floorDiv(now, DAY_MS) // 本次 UTC 日期。
        if (day != newDay) {
            val midnight = (day + 1) * DAY_MS // 第一条日期边界。
            val offset = (midnight - anchor) * MS // 旧段可分配的纳秒。
            val before = if (newDay > day && offset in 0..delta) offset else delta // 跳时或回拨。
            consume(before, anchor)
            seal()
            if (windows.isNotEmpty()) {
                val next = if (before < delta) newDay * DAY_MS else now // 新日重新锚定。
                begin(next)
                consume(delta - before, next)
            }
        } else {
            consume(delta, anchor)
        }
        previous = current
        anchor = now
    }

    /** 单段达到上限时保留余量，午夜重合时空段不会发布。 */
    private fun consume(elapsed: Long, from: Long) {
        if (windows.isEmpty()) return
        var remaining = elapsed // 尚未分配的前台时间。
        while (remaining > 0L) {
            val step = minOf(DAY_MS * MS - foreground, remaining) // 先处理最近的边界。
            foreground += step
            remaining -= step
            if (foreground == DAY_MS * MS) {
                seal()
                begin(minOf(from + (elapsed - remaining) / MS, (Math.floorDiv(from, DAY_MS) + 1) * DAY_MS - 1))
            }
        }
    }

    /** 同一段多次恢复覆盖保留原编号。 */
    private fun begin(time: Long) {
        if (id != null) return
        start = time
        id = UUID.randomUUID().toString()
    }

    /** 提交后清空原始统计。 */
    private fun seal() {
        publish(true)
        id = null
        foreground = 0L
        raw = 0L
        count = 0
    }

    /** 忽略不足一毫秒的分母。 */
    private fun publish(final: Boolean) {
        if (foreground >= MS) submit(SuspensionSnapshot(requireNotNull(id), start, ++revision, foreground, raw, count), final)
    }

    companion object {
        /** 一毫秒对应的纳秒。 */
        private const val MS = 1_000_000L
        /** UTC 日长度。 */
        private const val DAY_MS = 86_400_000L
        /** 后台确认等待纳秒。 */
        private const val WAIT = 700L * MS
        /** 与服务端有符号 32 位计数对齐。 */
        fun nextCount(value: Int) = if (value == Int.MAX_VALUE) value else value + 1
    }
}
