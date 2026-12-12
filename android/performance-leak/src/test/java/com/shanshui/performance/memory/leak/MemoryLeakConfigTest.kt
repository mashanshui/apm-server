package com.shanshui.performance.memory.leak

import com.shanshui.performance.memory.oom.OOMMonitorInitTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证 MemoryLeakConfig 校验边界及 KOOM 监控配置透传。 */
class MemoryLeakConfigTest {

    /** 验证未配置远程覆盖时保留 APM 原有 KOOM 默认行为。 */
    @Test
    fun keepsOriginalApmLeakDefaults() {
        /** 未显式覆盖的泄漏监控配置。 */
        val config = MemoryLeakConfig()
        assertEquals(0.9f, config.heapThreshold!!, 0.0001f)
        assertEquals(50, config.threadThreshold)
        assertEquals(300, config.fdThreshold)
        assertEquals(1, config.maxOverThresholdCount)
        assertEquals(3, config.analysisMaxTimesPerVersion)
        assertEquals(1_296_000_000L, config.analysisPeriodPerVersionMillis)
        assertEquals(5_000L, config.loopIntervalMillis)
        assertTrue(config.enableHprofDumpAnalysis)
    }

    /** 验证显式指定的阈值会传给 KOOM。 */
    @Test
    fun buildsKoomMonitorConfigFromCustomThresholds() {
        val config = MemoryLeakConfig(
            enabled = true,
            sampleRate = 0.25,
            enableHprofDumpAnalysis = false,
            heapThreshold = 0.85f,
            threadThreshold = 200,
            fdThreshold = 512,
            maxOverThresholdCount = 3,
            analysisMaxTimesPerVersion = 5,
            analysisPeriodPerVersionMillis = Int.MAX_VALUE.toLong(),
            loopIntervalMillis = 15_000L,
        )

        val koomConfig = OOMMonitorInitTask.buildMonitorConfig(config)

        assertEquals(0.85f, koomConfig.heapThreshold, 0.0001f)
        assertEquals(200, koomConfig.threadThreshold)
        assertEquals(512, koomConfig.fdThreshold)
        assertEquals(3, koomConfig.maxOverThresholdCount)
        assertEquals(5, koomConfig.analysisMaxTimesPerVersion)
        assertEquals(Int.MAX_VALUE, koomConfig.analysisPeriodPerVersion)
        assertEquals(15_000L, koomConfig.loopInterval)
        assertFalse(koomConfig.enableHprofDumpAnalysis)
        assertTrue(koomConfig.activityLeakConfig.enabled)
    }

    /** 验证越界的自定义参数不会被接收。 */
    @Test
    fun rejectsOutOfRangeThresholdsAndSampleRate() {
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(sampleRate = -0.01) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(sampleRate = 1.01) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(heapThreshold = 0.49f) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(heapThreshold = 0.99f) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(threadThreshold = 9) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(fdThreshold = 49) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(maxOverThresholdCount = 0) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(analysisMaxTimesPerVersion = 0) }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(analysisPeriodPerVersionMillis = 1_000L) }
        assertThrows(IllegalArgumentException::class.java) {
            MemoryLeakConfig(analysisPeriodPerVersionMillis = Int.MAX_VALUE.toLong() + 1L)
        }
        assertThrows(IllegalArgumentException::class.java) { MemoryLeakConfig(loopIntervalMillis = 999L) }
    }
}
