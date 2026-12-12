package com.shanshui.performance.remoteconfig

import com.shanshui.performance.AnrConfig
import com.shanshui.performance.CrashConfig
import com.shanshui.performance.JankConfig
import com.shanshui.performance.MemoryLeakConfig
import com.shanshui.performance.PerformanceConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 验证远程配置缓存读写容错、合并优先级、越界回退与确定性采样。 */
class RemoteConfigStoreAndMergerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun storeWritesAtomicallyAndToleratesCorruptFile() {
        val file = File(tempFolder.root, "remote-config.json")
        val store = RemoteConfigStore(file)
        assertNull(store.read())

        val cached = CachedRemoteConfig(
            version = 3L,
            customized = true,
            config = RemoteConfigSectionsDto(
                crash = CrashRemoteDto(enabled = true, nativeEnabled = false, uploadIntervalMillis = 60_000L, batchSize = 10),
            ),
        )
        store.write(cached)
        val loaded = store.read()
        assertEquals(3L, loaded?.version)
        assertEquals(false, loaded?.config?.crash?.nativeEnabled)

        file.writeText("{corrupt-json")
        assertNull(store.read())

        // JSON 格式正确但字段未知或越界，也不能作为有效缓存参与 ETag 协商。
        file.writeText("""{"schemaFormat":1,"version":4,"customized":true,"config":{"crash":{"sampleRate":0.5}}}""")
        assertNull(store.read())
        file.writeText("""{"schemaFormat":1,"version":4,"customized":true,"config":{"crash":{"uploadIntervalMillis":1}}}""")
        assertNull(store.read())
    }

    @Test
    fun remoteConfigOverridesLocalAndFallsBackOnDefaultOrInvalidPayload() {
        val local = PerformanceConfig(
            crash = CrashConfig(enabled = true, nativeEnabled = true, batchSize = 15),
            anr = AnrConfig(enabled = false, uploadEnabled = false),
            memoryLeak = MemoryLeakConfig(heapThreshold = 0.9f, threadThreshold = 50),
        )

        // 1. 默认态（customized = false）回落本地配置
        val defaultCache = CachedRemoteConfig(version = 2L, customized = false, config = null)
        assertEquals(local, RemoteConfigMerger.mergeOrFallback(local, defaultCache))

        // 2. 有效远程配置覆盖本地配置
        val validCache = CachedRemoteConfig(
            version = 3L,
            customized = true,
            config = RemoteConfigSectionsDto(
                crash = CrashRemoteDto(enabled = true, nativeEnabled = false, batchSize = 25),
                anr = AnrRemoteDto(enabled = true, uploadEnabled = true, sampleRate = 0.25),
                memoryLeak = MemoryLeakRemoteDto(heapThreshold = 0.85f, threadThreshold = 200),
            ),
        )
        val merged = RemoteConfigMerger.mergeOrFallback(local, validCache)
        assertFalse(merged.crash.nativeEnabled)
        assertEquals(25, merged.crash.batchSize)
        assertTrue(merged.anr.enabled)
        assertEquals(0.25, merged.anr.sampleRate, 0.0001)
        assertEquals(0.85f, merged.memoryLeak.heapThreshold!!, 0.0001f)
        assertEquals(200, merged.memoryLeak.threadThreshold!!)

        // 3. 越界远程配置自动回退到本地配置
        val invalidCache = CachedRemoteConfig(
            version = 4L,
            customized = true,
            config = RemoteConfigSectionsDto(
                crash = CrashRemoteDto(batchSize = 999),
            ),
        )
        assertEquals(local, RemoteConfigMerger.mergeOrFallback(local, invalidCache))
    }

    /** 远程配置未提供阈值时，继续使用宿主配置或 APM 默认值。 */
    @Test
    fun missingDeviceThresholdsFollowHostOrApmDefaults() {
        /** 服务端保存了其他配置，但没有指定堆和线程阈值。 */
        val remote = CachedRemoteConfig(
            version = 1L,
            customized = true,
            config = RemoteConfigSectionsDto(memoryLeak = MemoryLeakRemoteDto(fdThreshold = 1_000)),
        )
        /** 未提供覆盖时保留原有 APM 默认值。 */
        val defaults = RemoteConfigMerger.mergeOrFallback(PerformanceConfig(), remote).memoryLeak
        assertEquals(0.9f, defaults.heapThreshold!!, 0.0001f)
        assertEquals(50, defaults.threadThreshold)

        /** 宿主显式配置时，无远程覆盖的字段仍应保留宿主值。 */
        val host = PerformanceConfig(memoryLeak = MemoryLeakConfig(heapThreshold = 0.85f, threadThreshold = 400))
        val merged = RemoteConfigMerger.mergeOrFallback(host, remote).memoryLeak
        assertEquals(0.85f, merged.heapThreshold!!, 0.0001f)
        assertEquals(400, merged.threadThreshold!!)
    }

    @Test
    fun samplingDisablesUnsampledModulesWhileKeepingCrashAndAnrUploadEnabled() {
        val config = PerformanceConfig(
            crash = CrashConfig(enabled = true, nativeEnabled = true),
            anr = AnrConfig(enabled = true, uploadEnabled = true, sampleRate = 0.0),
            jank = JankConfig(enabled = true, sampleRate = 0.0),
            memoryLeak = MemoryLeakConfig(enabled = true, sampleRate = 0.0),
        )

        val sampled = RemoteConfigMerger.applySampling(config, "device-abc")
        assertTrue(sampled.crash.enabled)
        assertTrue(sampled.crash.nativeEnabled)
        assertFalse(sampled.anr.enabled)
        assertTrue(sampled.anr.uploadEnabled)
        assertFalse(sampled.jank.enabled)
        assertFalse(sampled.memoryLeak.enabled)
    }
}
