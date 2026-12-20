package com.shanshui.performance.fps

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.shanshui.performance.core.PerformanceEventContextFactory
import com.shanshui.performance.metrics.*
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** 使用独立测试应用，避免访问示例或宿主应用的历史队列。 */
@SdkSuppress(minSdkVersion = 24)
class FramePipelineTest {
    /** 在已完成首绘的窗口注入一次慢帧，复制系统回调供换代测试使用。 */
    private fun draw(scenario: ActivityScenario<Activity>, delay: Long): FrameMetrics {
        val received = LinkedBlockingQueue<FrameMetrics>() // 只收集本次慢帧。
        val probe = Window.OnFrameMetricsAvailableListener { _, frame, _ ->
            if (frame.getMetric(FrameMetrics.TOTAL_DURATION) >= delay * 1_000_000 &&
                frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L
            ) received.offer(FrameMetrics(frame))
        }
        var pending = true // 绘制监听仅在主线程访问。
        val draw = ViewTreeObserver.OnDrawListener {
            if (pending) {
                pending = false
                SystemClock.sleep(delay)
            }
        }
        scenario.onActivity {
            assertTrue(it.window.decorView.isHardwareAccelerated)
            it.window.addOnFrameMetricsAvailableListener(probe, Handler(Looper.getMainLooper()))
            it.window.decorView.viewTreeObserver.addOnDrawListener(draw)
            it.window.decorView.invalidate()
        }
        try {
            return requireNotNull(received.poll(6, TimeUnit.SECONDS))
        } finally {
            scenario.onActivity {
                it.window.removeOnFrameMetricsAvailableListener(probe)
                it.window.decorView.viewTreeObserver.removeOnDrawListener(draw)
            }
        }
    }

    /** 通过真实 Helper 的 start、setScene 和 close 驱动监听代次与覆盖状态。 */
    @Test fun sceneRegistration() {
        ActivityScenario.launch(Activity::class.java).use { scenario ->
            SystemClock.sleep(800)
            val stale = draw(scenario, 500) // 模拟排队等待投递的旧帧。
            val current = draw(scenario, 350) // 新场景真实慢帧。
            val totals = mutableListOf<FpsWindowSummary>() // 页面结算结果。
            val sealed = mutableListOf<SuspensionSnapshot>() // 最终进程区间。
            val callbacks = mutableListOf<Window.OnFrameMetricsAvailableListener>() // 捕获各代真实监听。
            var ms = 0L // 手动推进覆盖时钟。
            val helper = FpsHelperV2(summaryListener = { totals.add(it) })
            helper.suspension = SuspensionAccumulator({ ms * 1_000_000 }, { ms }, { _, _ -> {} }) { sample, final ->
                if (final) sealed.add(sample)
            }
            helper.registerListener = { window, listener, handler ->
                callbacks.add(listener)
                ms += 100 // 注册中不能计时。
                check(callbacks.size < 3) { "模拟重注册失败" }
                window.addOnFrameMetricsAvailableListener(listener, handler)
            }
            scenario.onActivity {
                val window = it.window // 同一窗口内完成切换，期间不触发其他绘制。
                try {
                    helper.start(window, "A")
                    ms += 500
                    helper.setScene("A")
                    assertEquals(1, callbacks.size)
                    helper.setScene("B")
                    callbacks.first().onFrameMetricsAvailable(window, stale, 0)
                    ms += 1000
                    callbacks[1].onFrameMetricsAvailable(window, current, 0)
                    helper.setScene("C")
                    assertFalse(helper.isRunning())
                    callbacks[1].onFrameMetricsAvailable(window, stale, 0)
                    ms += 2000
                } finally {
                    helper.close()
                    helper.suspension!!.close()
                }
            }
            assertEquals(3, callbacks.size)
            assertEquals("B", totals.single().scene)
            assertEquals(1L, totals.single().uiRefreshFrameCount)
            assertEquals(current.getMetric(FrameMetrics.TOTAL_DURATION), totals.single().totalFrameDurationNs)
            assertEquals(1500L, sealed.single().foregroundMs)
            assertEquals(1, sealed.single().count)
            assertEquals(current.getMetric(FrameMetrics.TOTAL_DURATION), sealed.single().rawNs)
        }
    }

    /** 接收真实批次，按请求关联第一次部分确认和第二次重复确认。 */
    private class Receipts : Dispatcher() {
        /** 记录解压后的完整事件以比较重试身份。 */
        val bodies = LinkedBlockingQueue<JSONArray>()

        /** 仅解压一次，双层压缩或错误编码均无法通过。 */
        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.headers.values("Content-Encoding") != listOf("gzip")) return MockResponse().setResponseCode(400)
            val body = JSONObject(GZIPInputStream(request.body.inputStream()).reader().use { it.readText() })
            val events = body.getJSONArray("events") // 使用请求的真实下标。
            val reply = JSONObject().put("requestId", body.getString("requestId")).put("retryAfterSeconds", 0)
            if (events.length() > 1) {
                val index = (0 until events.length()).single { events.getJSONObject(it).has("foregroundSuspensionSummary") }
                val issue = JSONObject().put("index", index).put("eventId", events.getJSONObject(index).getString("eventId"))
                    .put("retryable", true)
                reply.put("accepted", events.length() - 1).put("duplicate", 0).put("rejected", 1)
                    .put("errors", JSONArray().put(issue))
            } else reply.put("accepted", 0).put("duplicate", 1).put("rejected", 0)
            bodies.offer(events)
            return MockResponse().setBody(reply.toString())
        }
    }

    /** 真实慢帧触发两种事件，关闭封存后再启仅补传，核对部分确认后的队列。 */
    @Test fun mixedRetry() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val context = PerformanceEventContextFactory.create(app) // 两次启动共用运行身份。
        val receipts = Receipts() // 只模拟服务端业务确认。
        MockWebServer().use { server ->
            server.dispatcher = receipts
            server.start()
            TransportSession.create(NetworkConfig(server.url("/").toString(), "test")).use { session ->
                val memory = MemoryConfig(enabled = false) // 不引入内存事件。
                val owner = requireNotNull(MetricsComponent.start(app, FpsConfig(), memory, context, session))
                owner.use {
                    ActivityScenario.launch(Activity::class.java).use { scenario ->
                        SystemClock.sleep(1000)
                        draw(scenario, 350)
                        SystemClock.sleep(500)
                        owner.close()
                    }
                }
                val pending = requireNotNull(MetricsComponent.start(app, FpsConfig(enabled = false), memory,
                    context, session, uploadPendingFpsWhenDisabled = true))
                pending.use {
                    val first = requireNotNull(receipts.bodies.poll(8, TimeUnit.SECONDS)) // 首次混合批次。
                    assertEquals(2, first.length())
                    val events = List(2) { first.getJSONObject(it) } // 不依赖文件枚举次序。
                    assertTrue(events.single { it.has("frameSceneSummary") }.getJSONObject("frameSceneSummary")
                        .getLong("uiRefreshFrameCount") > 0)
                    val original = events.single { it.has("foregroundSuspensionSummary") }
                    assertTrue(original.getJSONObject("foregroundSuspensionSummary").getLong("suspensionDurationMs") >= 350)
                    pending.flushAsync()
                    val retry = requireNotNull(receipts.bodies.poll(8, TimeUnit.SECONDS)) // 冻结项。
                    assertEquals(1, retry.length())
                    assertEquals(original.toString(), retry.getJSONObject(0).toString())
                    val deadline = SystemClock.elapsedRealtime() + 5000 // 等待重复确认写回。
                    while (pending.pendingFpsEventCount() != 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(30)
                    assertEquals(0, pending.pendingFpsEventCount())
                }
                assertEquals(2, server.requestCount)
            }
        }
    }
}
