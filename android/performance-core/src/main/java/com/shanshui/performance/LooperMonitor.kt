package com.shanshui.performance

import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.util.Log
import android.util.Printer
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 借鉴 Tencent Matrix LooperMonitor 的 Printer 链与空闲检查设计，独立实现生命周期及快照。
 * 回调在目标线程同步执行，应避免磁盘、网络和重计算；本组件不负责上传。
 */
class LooperMonitor private constructor(val looper: Looper) : AutoCloseable {
    companion object {
        /** 每个 Looper 对应的进程内共享监听实例。 */
        private val monitors = mutableMapOf<Looper, LooperMonitor>()
        /** 按原入口获取主线程的共享实例。 */
        val sMainMonitor: LooperMonitor get() = of(Looper.getMainLooper())

        /** 同一 Looper 共享实例；工作线程退出前应主动关闭。 */
        fun of(looper: Looper): LooperMonitor = synchronized(monitors) {
            getOrCreate(looper).also { it.externallyOwned = true }
        }

        /** 取得受管监听；最后一个受管持有者释放时仅回收没有外部所有者的实例。 */
        fun subscribe(looper: Looper, listener: LooperListener): Subscription = synchronized(monitors) {
            /** 目标 Looper 当前共享的实例。 */
            val monitor = getOrCreate(looper)
            /** 同一监听对象的受管引用及独立转发器。 */
            val entry = monitor.managedListeners[listener] ?: ManagedListener(listener).also {
                monitor.managedListeners[listener] = it
                monitor.core.register(it.forwarder)
            }
            entry.count++
            Log.i("LooperMonitor", "受管监听已订阅")
            Subscription(monitor, listener)
        }

        /** 返回尚未关闭的共享实例，调用方须持有实例表锁。 */
        private fun getOrCreate(looper: Looper): LooperMonitor {
            return monitors[looper]?.takeUnless { it.core.isClosed } ?: LooperMonitor(looper).also {
                monitors[looper] = it
            }
        }
    }

    interface LooperListener {
        /** 仅在开始时判断；已开始的通知在仍注册时总会收到配对结束。 */
        fun isValid(): Boolean = true
        fun onMessageBegin(log: String, beginNs: Long)
        fun onMessageEnd(log: String, beginNs: Long, endNs: Long)
    }

    /** 接收已检测到的 Printer 覆盖中断，调用方应丢弃跨断点的配对状态。 */
    interface CoverageListener : LooperListener {
        /** 通知监听器已知的调度覆盖中断。 */
        fun onCoverageGap()
    }

    /** 每次订阅有独立关闭句柄，多次关闭只释放一次。 */
    class Subscription internal constructor(
        /** 当前句柄所属的共享监听实例。 */
        private val monitor: LooperMonitor,
        /** 本句柄持有的原始监听对象。 */
        private val listener: LooperListener,
    ) : AutoCloseable {
        /** 保证句柄最多释放一次。 */
        private val closed = AtomicBoolean(false)

        /** 返回最近一次确认的挂接状态。 */
        val attachmentState: AttachmentState get() = monitor.attachmentState

        /** 释放本次订阅及其持有的共享实例。 */
        override fun close() {
            if (closed.compareAndSet(false, true)) monitor.releaseManaged(listener)
        }
    }

    /** 受管监听使用独立转发器，避免注销外部直接注册的同一对象。 */
    private class ManagedListener(listener: LooperListener) {
        /** 指向同一监听对象的受管句柄数。 */
        var count = 0
        /** 与直接注册隔离的监听转发器。 */
        val forwarder = object : CoverageListener {
            /** 沿用原监听者的启用条件。 */
            override fun isValid(): Boolean = listener.isValid()
            /** 转发消息开始边界。 */
            override fun onMessageBegin(log: String, beginNs: Long) = listener.onMessageBegin(log, beginNs)
            /** 转发与开始边界配对的结束通知。 */
            override fun onMessageEnd(log: String, beginNs: Long, endNs: Long) =
                listener.onMessageEnd(log, beginNs, endNs)
            /** 仅在原监听者支持覆盖通知时转发断点。 */
            override fun onCoverageGap() {
                (listener as? CoverageListener)?.onCoverageGap()
            }
        }
    }

    data class RecordingConfig(
        val historyEnabled: Boolean = false,
        val denseEnabled: Boolean = false,
        val historyCapacity: Int = 200,
        val recentCapacity: Int = 5000,
    ) {
        init { require(historyCapacity > 0 && recentCapacity > 0) { "消息队列容量必须为正数" } }
    }

    /** endNs 为空表示仍执行；durationNs 是快照时观察到的耗时。 */
    data class MessageRecord(val log: String, val beginNs: Long, val endNs: Long?, val durationNs: Long)
    data class RecentSnapshot(val messages: List<MessageRecord>, val completedCount: Long, val durationNs: Long)
    enum class AttachmentState { PENDING, ATTACHED, REFLECTION_UNAVAILABLE, UNAVAILABLE, CLOSED }

    private val core = LooperDispatchCore(SystemClock::elapsedRealtimeNanos) {
        Log.e("LooperMonitor", "监听器执行失败", it)
    }
    private val handler = Handler(looper)
    private val managedListeners = IdentityHashMap<LooperListener, ManagedListener>()
    private var externallyOwned = false
    private var queue: MessageQueue? = null
    private val hook = LooperPrinterHook(object : LooperPrinterAccess {
        override fun read(): Printer? = Looper::class.java.getDeclaredField("mLogging").run {
            isAccessible = true
            get(looper) as Printer?
        }
        override fun write(printer: Printer?) = looper.setMessageLogging(printer)
    }, core, SystemClock::uptimeMillis) {
        Log.e("LooperMonitor", "无法安全访问 Looper Printer，停止自动挂接", it)
    }
    private val idle = MessageQueue.IdleHandler { hook.onIdle(); !core.isClosed }
    val attachmentState: AttachmentState get() = hook.state
    val listenerCount: Int get() = core.listenerCount

    // 在目标线程安装，兼容 API 21 的 myQueue，并串行处理日志与挂接。
    private val install = Runnable {
        if (!core.isClosed) hook.install()
        synchronized(hook) {
            if (!core.isClosed && hook.state == AttachmentState.ATTACHED) {
                queue = Looper.myQueue().also { it.addIdleHandler(idle) }
            }
        }
    }
    init {
        if (Looper.myLooper() === looper) install.run()
        else if (!handler.post(install)) hook.unavailable()
    }

    fun register(listener: LooperListener) = core.register(listener)
    fun unregister(listener: LooperListener) = core.unregister(listener)
    fun configureRecording(config: RecordingConfig) = core.configure(config)
    fun historySnapshot(includeCurrent: Boolean = true): List<MessageRecord> = core.history(includeCurrent)
    fun recentSnapshot(): RecentSnapshot = core.recent()
    fun clearRecentMessages() = core.clearRecent()

    /** 释放一个受管引用，保留其他受管或显式获取实例的所有者。 */
    private fun releaseManaged(listener: LooperListener) = synchronized(monitors) {
        /** 当前原始监听对象对应的受管引用。 */
        val entry = managedListeners[listener] ?: return@synchronized
        entry.count--
        if (entry.count == 0) {
            managedListeners.remove(listener)
            core.unregister(entry.forwarder)
        }
        Log.i("LooperMonitor", "受管监听已释放")
        if (managedListeners.isEmpty() && !externallyOwned) close()
    }

    /** 注销不补造结束通知，调用方应清理自己在回调中开启的外部资源。 */
    override fun close() {
        synchronized(monitors) {
            synchronized(hook) {
                core.close()
                managedListeners.clear()
                handler.removeCallbacks(install)
                queue?.removeIdleHandler(idle)
                queue = null
                hook.close()
            }
            if (monitors[looper] === this) monitors.remove(looper)
        }
    }
}
