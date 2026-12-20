package com.shanshui.performance

import android.os.Build
import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 仅在隔离示例应用中运行，注入非首绘绘制耗时并检查真实封存文件。 */
@RunWith(AndroidJUnit4::class)
class SuspensionInstrumentedTest {
    /** 当前应用正式队列，不读取其他应用。 */
    private val directory get() = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
        "performance-fps-reporter/events")

    /** 等待串行持久化，排除进入本次测试前的历史事件。 */
    private fun segments(): List<JSONObject> = directory.listFiles().orEmpty()
        .filter { it.extension == "json" }
        .mapNotNull { runCatching { JSONObject(it.readText()).getJSONObject("event") }.getOrNull() }
        .filter { it.has("foregroundSuspensionSummary") }

    /** 在两个实际页面间往返，即使停留超过后台确认时间也只封存一次。 */
    @Test fun activityRoundTrip() {
        if (Build.VERSION.SDK_INT < 24) return
        val previous = segments().map { it.getString("eventId") }.toSet() // 历史区间。
        ActivityScenario.launch(MainActivity::class.java).use { main ->
            SystemClock.sleep(900)
            main.onActivity { it.findViewById<android.view.View>(R.id.fpsTestButton).performClick() }
            SystemClock.sleep(1300)
            assertEquals(Lifecycle.State.CREATED, main.state)
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            SystemClock.sleep(1100)
            assertEquals(Lifecycle.State.RESUMED, main.state)
            assertTrue(segments().all { it.getString("eventId") in previous })
            main.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(1200)
            // 三段有效覆盖合并，排除页面切换间隙。
            val sample = segments().single { it.getString("eventId") !in previous }
            assertTrue(sample.getJSONObject("foregroundSuspensionSummary").getLong("foregroundDurationMs") >= 2000)
            main.moveToState(Lifecycle.State.RESUMED)
        }
    }

    /** 静止、无绘制阻塞、场景切换与慢帧，最后走真实后台确认。 */
    @Test fun observesDrawAndBackground() {
        val sdk = requireNotNull(PerformanceSdk.current()) // 使用宿主全量入口。
        if (Build.VERSION.SDK_INT < 24) {
            assertFalse(sdk.isFpsAvailable)
            assertTrue(segments().isEmpty())
            return
        }
        assertTrue(sdk.isFpsAvailable)
        val previous = segments().map { it.getString("eventId") }.toSet() // 排除恢复项。
        ActivityScenario.launch(TestFPSActivity::class.java).use { scenario ->
            SystemClock.sleep(1500)
            scenario.onActivity {
                assertTrue(it.window.decorView.isHardwareAccelerated)
                SystemClock.sleep(280)
            }
            SystemClock.sleep(400)
            scenario.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(1000)
            val quiet = segments().filterNot { it.getString("eventId") in previous }
            assertEquals(1, quiet.size)
            assertEquals(0, quiet.single().getJSONObject("foregroundSuspensionSummary").getInt("suspensionCount"))
            scenario.moveToState(Lifecycle.State.RESUMED)
            SystemClock.sleep(700)
            scenario.onActivity {
                it.findViewById<android.view.View>(R.id.startAutoScrollButton).performClick()
            }
            SystemClock.sleep(400)
            scenario.onActivity {
                it.findViewById<android.view.View>(R.id.stopAutoScrollButton).performClick()
                sdk.setFpsScene(it, "render-test")
                sdk.setFpsScene(it, "render-test")
            }
            SystemClock.sleep(400)
            val drawn = CountDownLatch(1) // 仅阻塞下一次绘制，避开首帧。
            val listener = ViewTreeObserver.OnDrawListener {
                if (drawn.count > 0) {
                    SystemClock.sleep(350)
                    drawn.countDown()
                }
            }
            scenario.onActivity {
                it.window.decorView.viewTreeObserver.addOnDrawListener(listener)
                it.window.decorView.invalidate()
            }
            assertTrue(drawn.await(5, TimeUnit.SECONDS))
            SystemClock.sleep(500)
            scenario.onActivity { it.window.decorView.viewTreeObserver.removeOnDrawListener(listener) }
            scenario.recreate()
            SystemClock.sleep(500)
            scenario.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(1100)
            val samples = segments().filterNot { it.getString("eventId") in previous }
            assertEquals(2, samples.size)
            val positive = samples.map { it.getJSONObject("foregroundSuspensionSummary") }
                .single { it.getInt("suspensionCount") > 0 }
            assertEquals("frame-metrics-v1", positive.getString("algorithmVersion"))
            assertEquals(200, positive.getInt("thresholdMs"))
            assertTrue(positive.getLong("suspensionDurationMs") >= 350)
            assertTrue(positive.getLong("foregroundDurationMs") >= 1500)
            sdk.flushAsync()
            SystemClock.sleep(1800)
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }
}
