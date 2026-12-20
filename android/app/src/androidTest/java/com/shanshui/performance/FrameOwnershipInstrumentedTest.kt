package com.shanshui.performance

import android.app.Application
import android.content.*
import android.os.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shanshui.performance.core.PerformanceEventContextFactory
import com.shanshui.performance.fps.FpsHelperV2
import com.shanshui.performance.metrics.MetricsComponent
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession
import java.util.concurrent.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在独立联调构建中检查实际进程和窗口监听。 */
@RunWith(AndroidJUnit4::class)
class FrameOwnershipInstrumentedTest {
    /** 宿主 Application。 */
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    /** 子进程使用真实系统进程名，借助非导出服务传回检测结果。 */
    @Test fun childDoesNotOwnQueue() {
        assumeTrue(BuildConfig.DEBUG)
        val result = ArrayBlockingQueue<Int>(1)
        val response = Messenger(Handler(Looper.getMainLooper()) { result.offer(it.what) })
        val connection = object : ServiceConnection {
            /** 通过 Messenger 请求检查。 */
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                Messenger(service).send(Message.obtain(null, 1).apply { replyTo = response })
            }
            /** 不在断开时推断成功。 */
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent().setClassName(app, "com.shanshui.performance.FrameProcessProbe")
        assertTrue(app.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try { assertEquals(1, result.poll(12, TimeUnit.SECONDS)) } finally { app.unbindService(connection) }
    }

    /** 全量占用期间拒绝其他会话；全量关闭后按需采集和补传分别获得新代次。 */
    @Test fun usesOneGeneration() {
        assumeTrue(Build.VERSION.SDK_INT >= 24 && BuildConfig.DEBUG)
        val sdk = requireNotNull(PerformanceSdk.current())
        val context = PerformanceEventContextFactory.create(app)
        val session = TransportSession.create(NetworkConfig("http://127.0.0.1:1/", "test"))
        val memory = MemoryConfig(enabled = false)
        /** 按需入口使用同一外部会话。 */
        fun start(rate: Double = 1.0) = requireNotNull(MetricsComponent.start(app, FpsConfig(sampleRate = rate), memory, context, session))
        try {
            assertTrue(sdk.isFpsAvailable)
            assertTrue(runCatching { start() }.exceptionOrNull() is IllegalStateException)
            sdk.close()
            val owner = start()
            val borrower = start()
            assertTrue(runCatching { start(0.0) }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { MetricsComponent.start(app, FpsConfig(), memory, context.copy(buildId = "other"), session) }
                .exceptionOrNull() is IllegalStateException)
            ActivityScenario.launch(TestFPSActivity::class.java).use { scenario ->
                SystemClock.sleep(800)
                scenario.onActivity { borrower.setFpsScene(it, "borrowed") }
                borrower.close()
                assertFalse(borrower.isFpsAvailable)
                assertTrue(owner.isFpsAvailable)
                assertEquals(1, Thread.getAllStackTraces().keys.count { it.name == "fps-upload" })
                val old = start()
                owner.close()
                assertFalse(old.isFpsAvailable)
                val pending = start(0.0)
                assertFalse(pending.isFpsAvailable)
                old.close()
                pending.close()
                start().close()
            }
            assertFalse(session.okHttpClient.dispatcher.executorService.isShutdown)
        } finally { session.close() }
    }

    /** 以同一静止页面分别采集真实 SDK 和仅 FPS 的系统跟踪，不主动请求刷新。 */
    @Test fun compareIdle() {
        assumeTrue(BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 24)
        ActivityScenario.launch(TestFPSActivity::class.java).use { scenario ->
            val helper = FpsHelperV2()
            SystemClock.sleep(1200)
            android.util.Log.i("FrameTrace", "combined")
            SystemClock.sleep(5000)
            requireNotNull(PerformanceSdk.current()).close()
            scenario.onActivity { helper.start(it.window) }
            SystemClock.sleep(1200)
            android.util.Log.i("FrameTrace", "baseline")
            SystemClock.sleep(5000)
            helper.close()
        }
    }
}
