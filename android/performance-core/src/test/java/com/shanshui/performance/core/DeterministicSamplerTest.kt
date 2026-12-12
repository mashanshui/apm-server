package com.shanshui.performance.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证确定性设备采样器的稳定性、边界值、单调扩量与模块隔离。 */
class DeterministicSamplerTest {

    @Test
    fun respectsBoundaryRates() {
        assertFalse(DeterministicSampler.shouldSample("device-1", "jank", 0.0))
        assertTrue(DeterministicSampler.shouldSample("device-1", "jank", 1.0))
        assertThrows(IllegalArgumentException::class.java) {
            DeterministicSampler.shouldSample("device-1", "jank", -0.1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeterministicSampler.shouldSample("device-1", "jank", 1.1)
        }
    }

    @Test
    fun isStableAndMonotonicAcrossRateIncrease() {
        var hitsAt20 = 0
        var hitsAt50 = 0
        for (i in 0 until 500) {
            val deviceId = "device-$i"
            val first20 = DeterministicSampler.shouldSample(deviceId, "jank", 0.2)
            val second20 = DeterministicSampler.shouldSample(deviceId, "jank", 0.2)
            assertEquals(first20, second20)

            val hit50 = DeterministicSampler.shouldSample(deviceId, "jank", 0.5)
            if (first20) {
                hitsAt20++
                assertTrue("device $deviceId hit at 0.2 must also hit at 0.5", hit50)
            }
            if (hit50) {
                hitsAt50++
            }
        }
        assertTrue("expected reasonable hit count at 0.2, got $hitsAt20", hitsAt20 in 60..140)
        assertTrue("expected reasonable hit count at 0.5, got $hitsAt50", hitsAt50 in 200..300)
    }

    @Test
    fun isolatesDifferentModulesForSameDevice() {
        var differences = 0
        for (i in 0 until 100) {
            val deviceId = "device-$i"
            val jankHit = DeterministicSampler.shouldSample(deviceId, "jank", 0.5)
            val anrHit = DeterministicSampler.shouldSample(deviceId, "anr", 0.5)
            if (jankHit != anrHit) {
                differences++
            }
        }
        assertTrue("expected independent module sampling, got $differences differences", differences > 20)
    }
}
