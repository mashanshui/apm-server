package com.shanshui.performance.remoteconfig

import android.app.Application
import com.shanshui.performance.AnrConfig
import com.shanshui.performance.ApplicationMetadata
import com.shanshui.performance.CrashConfig
import com.shanshui.performance.FpsConfig
import com.shanshui.performance.JankConfig
import com.shanshui.performance.MemoryConfig
import com.shanshui.performance.MemoryLeakConfig
import com.shanshui.performance.PerformanceConfig
import com.shanshui.performance.PerformanceSdk
import com.shanshui.performance.PerformanceSdkDependencies
import com.shanshui.performance.ServiceConfig
import com.shanshui.performance.anr.AnrHandle
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.core.SharedMetadataConfig
import com.shanshui.performance.crash.CrashHandle
import com.shanshui.performance.identity.RuntimeIdentity
import com.shanshui.performance.jank.JankHandle
import com.shanshui.performance.memory.leak.LeakHandle
import com.shanshui.performance.metrics.MetricsHandle
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File
import java.util.UUID

/** 使用 MockWebServer 验证远程配置拉取、304 协商、脏数据拦截及下次冷启动生效闭环。 */
class RemoteConfigFetcherIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** 本地模拟 HTTP 服务端。 */
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        PerformanceSdk.current()?.close()
        server.shutdown()
    }

    @Test
    fun fetchesValidConfigHandles304AndRejectsInvalidPayload() {
        val cacheFile = File(tempFolder.root, "remote-config.json")
        val store = RemoteConfigStore(cacheFile)
        val session = TransportSession.create(
            NetworkConfig(
                baseUrl = server.url("/").toString(),
                appKey = "test-app-key",
            ),
        )
        try {
            val fetcher = RemoteConfigFetcher(session, store)
            val local = PerformanceConfig()

            // 1. 首次拉取 200 并落盘
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("ETag", "\"1\"")
                    .setBody(
                        """
                        {
                          "version": 1,
                          "customized": true,
                          "config": {
                            "crash": { "enabled": true, "nativeEnabled": false, "uploadIntervalMillis": 45000, "batchSize": 12 },
                            "anr": { "enabled": true, "uploadEnabled": true, "sampleRate": 1.0, "uploadIntervalMillis": 60000 },
                            "memoryLeak": { "enabled": true, "sampleRate": 1.0, "heapThreshold": 0.85, "threadThreshold": 120 }
                          }
                        }
                        """.trimIndent(),
                    ),
            )
            assertTrue(fetcher.fetchOnce(local, "com.shanshui.demo"))
            val firstRequest = server.takeRequest()
            assertEquals("/ingest/v1/sdk-config", firstRequest.path)
            assertEquals("test-app-key", firstRequest.getHeader("X-App-Key"))
            assertEquals("com.shanshui.demo", firstRequest.getHeader("X-Package-Name"))
            assertEquals(1L, store.read()?.version)

            // 2. 第二次携带 If-None-Match 命中 304，保留缓存
            server.enqueue(MockResponse().setResponseCode(304).addHeader("ETag", "\"1\""))
            assertTrue(fetcher.fetchOnce(local, "com.shanshui.demo"))
            val secondRequest = server.takeRequest()
            assertEquals("\"1\"", secondRequest.getHeader("If-None-Match"))
            assertEquals(1L, store.read()?.version)

            // 3. 返回越界配置时丢弃并保留旧缓存
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "version": 2,
                          "customized": true,
                          "config": {
                            "crash": { "batchSize": 999 }
                          }
                        }
                        """.trimIndent(),
                    ),
            )
            assertFalse(fetcher.fetchOnce(local, "com.shanshui.demo"))
            assertEquals(1L, store.read()?.version)
        } finally {
            session.close()
        }
    }

    /** 拒绝未知字段、错误类型和各模块越界值，并保持原有缓存文件不变。 */
    @Test
    fun rejectsMalformedRemoteFieldsWithoutReplacingValidCache() {
        /** 待比较内容的本地缓存文件。 */
        val cacheFile = File(tempFolder.root, "strict-cache.json")
        /** 使用真实原子文件逻辑的测试存储。 */
        val store = RemoteConfigStore(cacheFile)
        store.write(CachedRemoteConfig(version = 1, customized = true, config = RemoteConfigSectionsDto()))
        /** 无效响应之前的完整缓存内容。 */
        val original = cacheFile.readBytes()
        /** 带测试 App Key 的网络会话。 */
        val session = TransportSession.create(NetworkConfig(server.url("/").toString(), "test-app-key"))
        try {
            /** 复用真实响应解析和缓存写入流程。 */
            val fetcher = RemoteConfigFetcher(session, store)
            /** 每一项单独覆盖一种非法字段、类型或取值。 */
            val invalidConfigs = listOf(
                "\"crash\":{\"sampleRate\":0.5}",
                "\"unknownModule\":{}",
                "\"crash\":{\"batchSize\":\"20\"}",
                "\"crash\":{\"batchSize\":20.5}",
                "\"crash\":{\"batchSize\":1e0}",
                "\"crash\":{\"enabled\":\"true\"}",
                "\"crash\":{\"uploadIntervalMillis\":1}",
                "\"anr\":{\"uploadIntervalMillis\":3600001}",
                "\"jank\":{\"minSampleIntervalMillis\":60001}",
                "\"fps\":{\"snapshotIntervalMillis\":999}",
                "\"memory\":{\"backgroundSamplingIntervalMillis\":4999}",
                "\"memoryLeak\":{\"heapThreshold\":0.99}",
                "\"memoryLeak\":{\"analysisPeriodPerVersionMillis\":2147483648}",
                "\"memoryLeak\":{\"vssSizeThreshold\":1000000}",
                "\"fps\":{\"sampleRate\":null}",
                "\"fps\":{\"sampleRate\":0.5,\"sampleRate\":0.7}",
            )
            for (config in invalidConfigs) {
                server.enqueue(MockResponse().setResponseCode(200).setBody(
                    "{\"version\":2,\"customized\":true,\"config\":{$config}}",
                ))
                assertFalse("应拒绝异常配置：$config", fetcher.fetchOnce(PerformanceConfig(), "com.shanshui.demo"))
                assertTrue("异常响应不能改写缓存", original.contentEquals(cacheFile.readBytes()))
                assertEquals(1L, store.read()?.version)
            }
            // 超大响应不能覆盖旧文件，即使响应头没有提供长度。
            server.enqueue(MockResponse().setResponseCode(200).setChunkedBody(" ".repeat(65_537), 512))
            assertFalse(fetcher.fetchOnce(PerformanceConfig(), "com.shanshui.demo"))
            assertTrue(original.contentEquals(cacheFile.readBytes()))
        } finally {
            session.close()
        }
    }

    /** 服务端完整六模块载荷的合法边界必须可以解析并写入缓存。 */
    @Test
    fun acceptsCompleteServerPayloadAtValidBoundaries() {
        /** 存储合法服务端配置的临时文件。 */
        val store = RemoteConfigStore(File(tempFolder.root, "all-fields.json"))
        /** 与模拟服务通信的网络会话。 */
        val session = TransportSession.create(NetworkConfig(server.url("/").toString(), "test-app-key"))
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """
                {"version":2,"customized":true,"config":{
                  "crash":{"enabled":true,"nativeEnabled":false,"uploadIntervalMillis":1000,"batchSize":50},
                  "anr":{"enabled":true,"uploadEnabled":true,"sampleRate":0.5,"uploadIntervalMillis":3600000},
                  "jank":{"enabled":true,"sampleRate":1.0,"foregroundOnly":true,"enableSyncSampling":true,
                    "enableAsyncSampling":true,"minSampleIntervalMillis":60000,"asyncSampleIntervalMillis":60000,
                    "enableJniHook":false,"enableObjectAllocation":false,"enableWakeup":false,"enableRusage":false,
                    "enableStackCaptureStats":false,"uploadIntervalMillis":1000},
                  "fps":{"enabled":true,"sampleRate":0.0,"snapshotIntervalMillis":300000,"uploadIntervalMillis":1000,"batchSize":1},
                  "memory":{"enabled":true,"sampleRate":1.0,"foregroundSamplingIntervalMillis":1000,
                    "backgroundSamplingIntervalMillis":600000,"uploadIntervalMillis":3600000,"batchSize":50},
                  "memoryLeak":{"enabled":true,"sampleRate":1.0,"enableHprofDumpAnalysis":true,"heapThreshold":0.98,
                    "threadThreshold":2000,"fdThreshold":4096,"maxOverThresholdCount":20,
                    "analysisMaxTimesPerVersion":100,"analysisPeriodPerVersionMillis":2147483647,"loopIntervalMillis":300000}
                }}
                """.trimIndent(),
            ))
            assertTrue(RemoteConfigFetcher(session, store).fetchOnce(PerformanceConfig(), "com.shanshui.demo"))
            /** 拉取后重新读取的缓存快照。 */
            val cached = store.read()!!
            /** 六模块配置内容。 */
            val sections = cached.config!!
            /** 内存泄漏监控配置。 */
            val leak = sections.memoryLeak!!
            assertEquals(2L, cached.version)
            assertEquals(50, sections.crash!!.batchSize)
            assertEquals(60_000L, sections.jank!!.asyncSampleIntervalMillis)
            assertEquals(0.98f, leak.heapThreshold!!, 0.0001f)
            assertEquals(Int.MAX_VALUE.toLong(), leak.analysisPeriodPerVersionMillis)
        } finally {
            session.close()
        }
    }

    /** 缓存本身无法与宿主配置合并时不能发送旧 ETag，避免 304 导致永久回落。 */
    @Test
    fun invalidCachedCombinationFetchesWithoutEtag() {
        /** 含有跨字段冲突的本地缓存。 */
        val store = RemoteConfigStore(File(tempFolder.root, "invalid-relation.json"))
        store.write(CachedRemoteConfig(
            version = 8,
            customized = true,
            config = RemoteConfigSectionsDto(jank = JankRemoteDto(
                enableAsyncSampling = true, minSampleIntervalMillis = 100, asyncSampleIntervalMillis = 50,
            )),
        ))
        /** 与模拟服务通信的网络会话。 */
        val session = TransportSession.create(NetworkConfig(server.url("/").toString(), "test-app-key"))
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody("{\"version\":9,\"customized\":false}"))
            assertTrue(RemoteConfigFetcher(session, store).fetchOnce(PerformanceConfig(), "com.shanshui.demo"))
            assertEquals(null, server.takeRequest().getHeader("If-None-Match"))
            assertEquals(9L, store.read()?.version)
            assertFalse(store.read()!!.customized)
        } finally {
            session.close()
        }
    }

    /** 同版本号在不同服务地址或 App Key 下仍独立协商和缓存。 */
    @Test
    fun isolatesCachedVersionsByServiceAndAppKey() {
        /** 三个独立的配置来源，前两个共用同一服务地址。 */
        val networks = listOf(
            NetworkConfig(server.url("/").toString(), "key-a"),
            NetworkConfig(server.url("/").toString(), "key-b"),
            NetworkConfig(server.url("/another/").toString(), "key-a"),
        )
        for ((index, network) in networks.withIndex()) {
            /** 独立服务均从版本 1 开始，以不同 FD 阈值区分。 */
            val fd = 300 + index
            server.enqueue(MockResponse().setBody(
                """{"version":1,"customized":true,"config":{"memoryLeak":{"fdThreshold":$fd}}}""",
            ))
            TransportSession.create(network).use { session ->
                /** 每个地址与密钥组合独享的缓存。 */
                val store = RemoteConfigStore.forSession(tempFolder.root, session)
                assertNull(store.read())
                assertTrue(RemoteConfigFetcher(session, store).fetchOnce(PerformanceConfig(), "com.shanshui.demo"))
                assertNull(server.takeRequest().getHeader("If-None-Match"))
                assertEquals(fd, store.read()?.config?.memoryLeak?.fdThreshold)
            }
        }
        for ((index, network) in networks.withIndex()) {
            server.enqueue(MockResponse().setResponseCode(304))
            TransportSession.create(network).use { session ->
                /** 回到原来源时双方仍协商该来源的版本。 */
                val store = RemoteConfigStore.forSession(tempFolder.root, session)
                assertTrue(RemoteConfigFetcher(session, store).fetchOnce(PerformanceConfig(), "com.shanshui.demo"))
                assertEquals("\"1\"", server.takeRequest().getHeader("If-None-Match"))
                assertEquals(300 + index, store.read()?.config?.memoryLeak?.fdThreshold)
            }
        }
    }

    @Test
    fun sdkColdStartAppliesCachedRemoteConfigAndRespectsRemoteConfigDisabledFlag() {
        val cacheFile = File(tempFolder.root, "sdk-cache.json")
        val store = RemoteConfigStore(cacheFile)
        store.write(
            CachedRemoteConfig(
                version = 5L,
                customized = true,
                config = RemoteConfigSectionsDto(
                    crash = CrashRemoteDto(nativeEnabled = false, batchSize = 11),
                    anr = AnrRemoteDto(enabled = true, uploadEnabled = true, sampleRate = 0.0),
                    jank = JankRemoteDto(sampleRate = 0.0),
                    fps = FpsRemoteDto(sampleRate = 0.0),
                    memory = MemoryRemoteDto(sampleRate = 0.0),
                    memoryLeak = MemoryLeakRemoteDto(heapThreshold = 0.82f, sampleRate = 0.0),
                ),
            ),
        )

        var capturedCrash: CrashConfig? = null
        var capturedAnr: AnrConfig? = null
        var capturedLeak: MemoryLeakConfig? = null
        /** Leak 未命中采样时是否保留历史报告上传。 */
        var capturedUploadPendingReports = false
        /** Jank 未命中采样时收到的历史产物补传标记。 */
        var pendingJank = false
        /** FPS 未命中采样时收到的历史队列补传标记。 */
        var pendingFps = false
        /** 内存峰值未命中采样时收到的历史队列补传标记。 */
        var pendingMemory = false
        /** 是否请求启动异步拉取。 */
        var fetchStarted = false

        val deps = object : PerformanceSdkDependencies {
            override fun createSession(config: NetworkConfig): TransportSession = TransportSession.create(config)
            override fun createContext(application: Application, metadataConfig: SharedMetadataConfig): PerformanceEventContext {
                val id = UUID.randomUUID().toString()
                return PerformanceEventContext(
                    runtimeIdentity = RuntimeIdentity(id, id),
                    anonymousDeviceId = "stable-device-id",
                    applicationMetadata = ApplicationMetadata("com.shanshui.demo", "1.0.0", 1),
                    buildId = "build-1",
                )
            }
            override fun createCrash(application: Application, config: CrashConfig, context: PerformanceEventContext, session: TransportSession, schemaVersion: Int): CrashHandle? {
                capturedCrash = config
                return null
            }
            override fun createAnr(application: Application, config: AnrConfig, context: PerformanceEventContext, session: TransportSession): AnrHandle? {
                capturedAnr = config
                return null
            }
            /** 记录 Jank 未命中后是否只启用历史补传。 */
            override fun createJank(
                application: Application, config: JankConfig, context: PerformanceEventContext,
                session: TransportSession, uploadPendingArtifactsWhenDisabled: Boolean,
            ): JankHandle? {
                pendingJank = uploadPendingArtifactsWhenDisabled
                if (pendingJank) assertFalse(config.enabled)
                return null
            }

            /** 记录 FPS 和内存峰值是否在关闭采集后继续补传。 */
            override fun createMetrics(
                application: Application, fpsConfig: FpsConfig, memoryConfig: MemoryConfig,
                context: PerformanceEventContext, session: TransportSession,
                uploadPendingFpsWhenDisabled: Boolean, uploadPendingMemoryWhenDisabled: Boolean,
            ): MetricsHandle? {
                pendingFps = uploadPendingFpsWhenDisabled
                pendingMemory = uploadPendingMemoryWhenDisabled
                if (pendingFps) assertFalse(fpsConfig.enabled)
                if (pendingMemory) assertFalse(memoryConfig.enabled)
                return null
            }
            /** 记录 Leak 的实际配置和历史报告补传策略。 */
            override fun createLeak(application: Application, config: MemoryLeakConfig, context: PerformanceEventContext, session: TransportSession, uploadPendingReportsWhenDisabled: Boolean): LeakHandle? {
                capturedLeak = config
                capturedUploadPendingReports = uploadPendingReportsWhenDisabled
                return null
            }
            /** 为此生命周期测试提供预置缓存。 */
            override fun createRemoteConfigStore(application: Application, session: TransportSession): RemoteConfigStore = store
            override fun startRemoteConfigFetch(session: TransportSession, store: RemoteConfigStore, localConfig: PerformanceConfig, packageName: String): Closeable {
                fetchStarted = true
                return Closeable { }
            }
        }

        // 1. 启用远程配置：冷启动直接合并缓存 + 执行采样（ANR sampleRate=0.0 仅关闭采集，保留 uploadEnabled）
        val sdk1 = PerformanceSdk.initializeForTesting(
            application = Application(),
            appKey = "key-1",
            config = PerformanceConfig(service = ServiceConfig(baseUrl = server.url("/").toString(), remoteConfigEnabled = true)),
            dependencies = deps,
        )
        assertTrue(fetchStarted)
        assertNotNull(capturedCrash)
        assertFalse(capturedCrash!!.nativeEnabled)
        assertEquals(11, capturedCrash!!.batchSize)
        assertFalse(capturedAnr!!.enabled)
        assertTrue(capturedAnr!!.uploadEnabled)
        assertEquals(0.82f, capturedLeak!!.heapThreshold!!, 0.0001f)
        assertFalse(capturedLeak!!.enabled)
        assertTrue(capturedUploadPendingReports)
        assertTrue(pendingJank)
        assertTrue(pendingFps)
        assertTrue(pendingMemory)
        sdk1.close()

        // 2. 关闭远程配置开关：忽略缓存且不发起后台拉取
        fetchStarted = false
        val sdk2 = PerformanceSdk.initializeForTesting(
            application = Application(),
            appKey = "key-1",
            config = PerformanceConfig(service = ServiceConfig(baseUrl = server.url("/").toString(), remoteConfigEnabled = false)),
            dependencies = deps,
        )
        assertFalse(fetchStarted)
        assertTrue(capturedCrash!!.nativeEnabled)
        assertEquals(20, capturedCrash!!.batchSize)
        assertEquals(0.9f, capturedLeak!!.heapThreshold!!, 0.0001f)
        assertFalse(pendingJank)
        assertFalse(pendingFps)
        assertFalse(pendingMemory)
        assertFalse(capturedUploadPendingReports)
        sdk2.close()

        // 宿主主动关闭 Leak 时，即使采样率为 0，也不额外启动历史报告上传器。
        /** 宿主主动关闭 Leak 的 SDK 实例。 */
        val sdk3 = PerformanceSdk.initializeForTesting(
            application = Application(),
            appKey = "key-1",
            config = PerformanceConfig(
                service = ServiceConfig(baseUrl = server.url("/").toString(), remoteConfigEnabled = false),
                memoryLeak = MemoryLeakConfig(enabled = false, sampleRate = 0.0),
            ),
            dependencies = deps,
        )
        assertFalse(capturedLeak!!.enabled)
        assertFalse(capturedUploadPendingReports)
        sdk3.close()
    }
}
