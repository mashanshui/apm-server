package com.shanshui.modularconsumer.leak

import android.app.Application
import android.util.Log
import com.shanshui.performance.core.PerformanceEventContextFactory
import com.shanshui.performance.core.SharedMetadataConfig
import com.shanshui.performance.memory.leak.LeakComponent
import com.shanshui.performance.memory.leak.LeakHandle
import com.shanshui.performance.memory.leak.MemoryLeakConfig
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession

/** 仅通过发布的 Leak 坐标初始化 APM 和 KOOM。 */
class LeakConsumerApplication : Application() {
    /** 当前 Leak 组件句柄。 */
    private var leakHandle: LeakHandle? = null
    /** 当前共享网络会话。 */
    private var transport: TransportSession? = null

    /** 在主进程启动检测；分析进程通过同一入口完成 KOOM 准备。 */
    override fun onCreate() {
        super.onCreate()
        val context = PerformanceEventContextFactory.create(this, SharedMetadataConfig())
        val session = TransportSession.create(NetworkConfig("http://127.0.0.1:1/", "consumer-key"))
        transport = session
        leakHandle = LeakComponent.start(this, MemoryLeakConfig(enabled = true), context, session)
        Log.i("LeakConsumerSmoke", "Leak component initialized available=${leakHandle?.isAvailable}")
    }

    /** 检查主进程的 Leak 可用状态并关闭当前会话。 */
    fun runSmokeCycle(): Boolean {
        val available = leakHandle?.isAvailable == true
        leakHandle?.close()
        leakHandle = null
        transport?.close()
        transport = null
        Log.i("LeakConsumerSmoke", "Leak component closed available=$available")
        return available
    }
}
