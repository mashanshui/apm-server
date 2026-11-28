package com.shanshui.performance

import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shanshui.performance.LooperMonitor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 验证当前示例页面的生命周期不会改变独立 Looper 监听数量。 */
@RunWith(AndroidJUnit4::class)
class LooperLifecycleInstrumentedTest {
    /** 当前卡顿页不注册 Looper 监听，重建和销毁应保留原有数量。 */
    @Test
    fun recreationPreservesExistingListeners() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val monitor = LooperMonitor.sMainMonitor
        val baseline = monitor.listenerCount
        val scenario = ActivityScenario.launch(TestJankActivity::class.java)
        try {
            scenario.onActivity { assertEquals(baseline, monitor.listenerCount) }
            repeat(3) {
                scenario.recreate()
                scenario.onActivity { assertEquals(baseline, monitor.listenerCount) }
            }
            assertEquals(LooperMonitor.AttachmentState.ATTACHED, monitor.attachmentState)
        } finally { scenario.close() }
        instrumentation.waitForIdleSync()
        assertEquals(baseline, monitor.listenerCount)
    }

    /** 首页只提供导航，不再注册卡顿示例监听。 */
    @Test
    fun mainPageDoesNotRegisterJankListener() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val monitor = LooperMonitor.sMainMonitor
        val baseline = monitor.listenerCount
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { assertEquals(baseline, monitor.listenerCount) }
        } finally { scenario.close() }
    }

    /** 暂停和恢复卡顿页均不影响其他监听。 */
    @Test
    fun pausedJankPagePreservesExistingListeners() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val monitor = LooperMonitor.sMainMonitor
        val baseline = monitor.listenerCount
        val scenario = ActivityScenario.launch(TestJankActivity::class.java)
        try {
            repeat(2) {
                scenario.onActivity { assertEquals(baseline, monitor.listenerCount) }
                scenario.moveToState(Lifecycle.State.CREATED)
                instrumentation.waitForIdleSync()
                assertEquals(baseline, monitor.listenerCount)
                scenario.moveToState(Lifecycle.State.RESUMED)
            }
            scenario.onActivity { assertEquals(baseline, monitor.listenerCount) }
        } finally { scenario.close() }
        instrumentation.waitForIdleSync()
        assertEquals(baseline, monitor.listenerCount)
    }
}
