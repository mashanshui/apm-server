package com.shanshui.performance.memory.oom

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shanshui.performance.memory.leak.MemoryLeakConfig
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 验证设备上最终应用的 KOOM 阈值保留 APM 原有默认行为。 */
@RunWith(AndroidJUnit4::class)
class KoomDefaultsInstrumentedTest {
    /** 将原有固定阈值透传到设备上的 KOOM 实例配置。 */
    @Test
    fun defaultMonitorConfigPreservesApmDefaults() {
        /** APM 未指定自定义阈值时构造的配置。 */
        val actual = OOMMonitorInitTask.buildMonitorConfig(MemoryLeakConfig())

        assertEquals(0.9f, actual.heapThreshold, 0.0001f)
        assertEquals(50, actual.threadThreshold)
        assertEquals(300, actual.fdThreshold)
        assertEquals(1, actual.maxOverThresholdCount)
        assertEquals(3, actual.analysisMaxTimesPerVersion)
        assertEquals(1_296_000_000, actual.analysisPeriodPerVersion)
        assertEquals(5_000L, actual.loopInterval)
        assertEquals(true, actual.enableHprofDumpAnalysis)
    }
}
