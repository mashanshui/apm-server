package com.shanshui.performance.crash

import com.shanshui.performance.ApplicationMetadata
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.identity.RuntimeIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证 CrashComponent 装配配置时包名与应用帧前缀的隔离行为。 */
class CrashComponentConfigTest {

    /**
     * 指定 applicationPackage 时，上报事件仍保持 Application 安装包名，
     * 堆栈应用帧仅按 applicationPackage 匹配。
     */
    @Test
    fun applicationPackageOnlyControlsApplicationFramesWithoutOverridingUploadPackageName() {
        val context = testContext(packageName = "com.vendor.shell.debug", buildId = "shared-build-1")
        val config = CrashConfig(applicationPackage = "com.biz.feature")

        val reporterConfig = CrashComponent.buildReporterConfig(config, context)

        // 上报 packageName 必须保持宿主安装包名，避免触发服务端 PACKAGE_NAME_MISMATCH。
        assertEquals("com.vendor.shell.debug", reporterConfig.packageName)
        assertEquals("com.biz.feature", reporterConfig.applicationPackage)
        assertEquals("shared-build-1", reporterConfig.buildId)

        val factory = CrashEventFactory(
            config = reporterConfig,
            serviceConfig = CrashServiceConfig(
                baseUrl = "http://10.0.2.2:8080",
                appKey = "test-app-key",
            ),
            sessionId = context.runtimeIdentity.sessionId,
            processId = context.runtimeIdentity.processId,
            anonymousDeviceId = context.anonymousDeviceId,
            deviceInfo = CrashDeviceInfo(osVersion = "35", deviceModel = "Pixel Test"),
            networkTypeProvider = { "wifi" },
            clock = { 1_726_000_000_000L },
            idGenerator = { "event-1" },
        )

        val startEvent = factory.appStart()
        assertEquals("com.vendor.shell.debug", startEvent.packageName)

        val error = IllegalStateException("boom").apply {
            stackTrace = arrayOf(
                StackTraceElement("com.biz.feature.HomeScreen", "render", "HomeScreen.kt", 42),
                StackTraceElement("com.vendor.shell.debug.AppShell", "onCreate", "AppShell.kt", 18),
            )
        }
        val crashEvent = factory.crash(error)
        val frames = requireNotNull(crashEvent.crash?.throwableChain).first().frames

        assertEquals("com.vendor.shell.debug", crashEvent.packageName)
        assertTrue(frames[0].applicationFrame == true)
        assertFalse(frames[1].applicationFrame == true)
    }

    /** 未设置 applicationPackage 时默认回退 Application 包名，且支持 CrashConfig 单独覆盖 buildId。 */
    @Test
    fun defaultsApplicationPackageToMetadataAndAllowsCrashBuildIdOverride() {
        val context = testContext(packageName = "com.example.demo", buildId = "shared-build-2")
        val config = CrashConfig(buildId = "crash-only-build")

        val reporterConfig = CrashComponent.buildReporterConfig(config, context)

        assertEquals("com.example.demo", reporterConfig.packageName)
        assertEquals("com.example.demo", reporterConfig.applicationPackage)
        assertEquals("crash-only-build", reporterConfig.buildId)
    }

    /** 构造最小测试事件上下文。 */
    private fun testContext(
        packageName: String,
        buildId: String,
    ): PerformanceEventContext = PerformanceEventContext(
        runtimeIdentity = RuntimeIdentity(
            sessionId = "22222222-2222-4222-8222-222222222222",
            processId = "11111111-1111-4111-8111-111111111111",
        ),
        anonymousDeviceId = "anon-device-1",
        applicationMetadata = ApplicationMetadata(
            packageName = packageName,
            versionName = "1.2.3",
            versionCode = 123,
        ),
        buildId = buildId,
        environment = "debug",
        channel = "official",
    )
}
