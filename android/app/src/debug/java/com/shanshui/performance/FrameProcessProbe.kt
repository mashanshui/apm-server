package com.shanshui.performance

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.shanshui.performance.core.PerformanceEventContextFactory
import com.shanshui.performance.metrics.MetricsComponent
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession

/** 在独立进程核对全量、按需和仅补传入口均不可获取帧队列。 */
class FrameProcessProbe : Service() {
    /** 只返回布尔结果，不传递设备或运行身份。 */
    override fun onBind(intent: Intent) = Messenger(Handler(Looper.getMainLooper()) { request ->
        val context = PerformanceEventContextFactory.create(application)
        val session = TransportSession.create(NetworkConfig("http://127.0.0.1:1/", "test"))
        try {
            val handles = listOf(true, false).map { enabled ->
                MetricsComponent.start(application, FpsConfig(enabled = enabled), MemoryConfig(enabled = false),
                    context, session, uploadPendingFpsWhenDisabled = !enabled)
            }
            val isolated = handles.all { it == null } && PerformanceSdk.current()?.isFpsAvailable != true &&
                Thread.getAllStackTraces().keys.none { it.name.startsWith("fps-") }
            handles.forEach { it?.close() }
            request.replyTo.send(Message.obtain(null, if (isolated) 1 else 0))
        } finally { session.close() }
        true
    }).binder
}
