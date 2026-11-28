package com.shanshui.performance

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** 仅供隔离验收构造连续长消息和随后执行中的消息。 */
object AnrTimelineAcceptanceProbe {
    /** 在主线程依次安排两条长消息和一条较晚结束的消息。 */
    @JvmStatic
    fun schedule() {
        /** 任务按插入顺序在主线程调度。 */
        val handler = Handler(Looper.getMainLooper())
        repeat(2) { index ->
            handler.post {
                Log.i(TAG, "连续长消息开始：${index + 1}")
                // 第二条消息尝试跨过输入超时，便于观察采样时刚开始的后续消息。
                SystemClock.sleep(if (index == 0) 2_500 else 5_007)
                Log.i(TAG, "连续长消息结束：${index + 1}")
            }
        }
        handler.post {
            Log.i(TAG, "后续消息开始")
            SystemClock.sleep(10_000)
            Log.i(TAG, "后续消息结束")
        }
        Log.i(TAG, "连续消息已排队")
    }

    /** 不记录事件内容的测试日志标签。 */
    private const val TAG = "AnrTimelineProbe"
}
