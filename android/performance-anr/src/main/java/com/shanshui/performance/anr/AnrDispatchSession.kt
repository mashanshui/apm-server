package com.shanshui.performance.anr

import android.os.Looper
import android.util.Log
import com.shanshui.performance.LooperMonitor
import java.io.Closeable

/** 将一份消息记录器和受管监听绑定到 ANR 会话生命周期。 */
internal class AnrDispatchSession private constructor(
    /** 仅属于当前 ANR 会话的聚合状态。 */
    private val recorder: AnrDispatchRecorder,
    /** 监听挂接失败时为空，原 ANR 采集仍可继续。 */
    private val subscription: LooperMonitor.Subscription?,
) : Closeable {
    /** 读取当前会话采样，挂接不可用时保留受控原因。 */
    fun snapshot(): AnrDispatchTimeline = recorder.snapshot(
        subscription?.attachmentState ?: LooperMonitor.AttachmentState.UNAVAILABLE,
    )

    /** 只释放本会话持有的监听。 */
    override fun close() {
        try {
            subscription?.close()
        } finally {
            // 即使注销失败，也不能让已关闭的会话保留消息现场。
            recorder.close()
        }
        Log.i(TAG, "ANR 消息调度会话已关闭")
    }

    companion object {
        /** 创建记录器并尝试获取主 Looper 的受管监听。 */
        fun start(): AnrDispatchSession {
            /** 当前 ANR 会话独立使用的聚合器。 */
            val recorder = AnrDispatchRecorder()
            /** 失败只影响调度分区，不能阻断原有 ANR 信号采集。 */
            val subscription = try {
                LooperMonitor.subscribe(Looper.getMainLooper(), recorder)
            } catch (failure: RuntimeException) {
                Log.w(TAG, "ANR 消息调度监听不可用：${failure.javaClass.simpleName}")
                null
            } catch (failure: LinkageError) {
                Log.w(TAG, "ANR 消息调度监听不可用：${failure.javaClass.simpleName}")
                null
            }
            Log.i(TAG, "ANR 消息调度会话已创建，挂接状态=${subscription?.attachmentState ?: "UNAVAILABLE"}")
            return AnrDispatchSession(recorder, subscription)
        }

        /** 不包含消息内容的日志标签。 */
        private const val TAG = "AnrDispatchSession"
    }
}
