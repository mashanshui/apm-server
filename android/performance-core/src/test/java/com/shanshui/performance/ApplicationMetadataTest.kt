package com.shanshui.performance

import com.shanshui.performance.core.PerformanceEventContextFactory
import com.shanshui.performance.core.SharedMetadataConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Application 元数据派生、Manifest BUILD_ID 解析优先级与异常回退测试。 */
class ApplicationMetadataTest {
    /** 验证版本名和版本号组成默认 buildId。 */
    @Test
    fun derivesBuildIdFromVersionAndCode() {
        val metadata = ApplicationMetadataResolver.fromValues(
            packageName = "com.shanshui.performance",
            versionName = "2.4.1",
            versionCode = 17,
        )
        assertEquals("com.shanshui.performance", metadata.packageName)
        assertEquals("2.4.1", metadata.versionName)
        assertEquals(17, metadata.versionCode)
        assertNull(metadata.manifestBuildId)
        assertEquals("2.4.1-17", metadata.defaultBuildId)
    }

    /** 验证版本号超出协议范围时拒绝配置。 */
    @Test
    fun rejectsVersionCodeOutsideProtocolRange() {
        assertThrows(IllegalArgumentException::class.java) {
            ApplicationMetadataResolver.fromValues(
                packageName = "com.shanshui.performance",
                versionName = "1.0",
                versionCode = Int.MAX_VALUE.toLong() + 1,
            )
        }
    }

    /** 验证显式配置 > Manifest 注入值 > defaultBuildId 三级优先级。 */
    @Test
    fun resolvesBuildIdByExplicitThenManifestThenDefaultPriority() {
        val withManifest = ApplicationMetadataResolver.fromValues(
            packageName = "com.shanshui.performance",
            versionName = "2.4.1",
            versionCode = 17,
            manifestBuildId = "2.4.1-17-20261226120000000-abcd1234",
        )
        assertEquals("2.4.1-17-20261226120000000-abcd1234", withManifest.manifestBuildId)

        // 1. 宿主显式传入 ServiceConfig.buildId 时优先使用显式值。
        assertEquals(
            "manual-override-build",
            PerformanceEventContextFactory.resolveBuildId(
                metadata = withManifest,
                metadataConfig = SharedMetadataConfig(buildId = "manual-override-build"),
            ),
        )

        // 2. 宿主未显式传入时使用 Manifest 注入的 buildId。
        assertEquals(
            "2.4.1-17-20261226120000000-abcd1234",
            PerformanceEventContextFactory.resolveBuildId(
                metadata = withManifest,
                metadataConfig = SharedMetadataConfig(buildId = null),
            ),
        )

        // 3. 既未显式传入也未注入 Manifest 值时回退到 defaultBuildId。
        val withoutManifest = ApplicationMetadataResolver.fromValues(
            packageName = "com.shanshui.performance",
            versionName = "2.4.1",
            versionCode = 17,
            manifestBuildId = null,
        )
        assertEquals(
            "2.4.1-17",
            PerformanceEventContextFactory.resolveBuildId(
                metadata = withoutManifest,
                metadataConfig = SharedMetadataConfig(buildId = null),
            ),
        )
    }

    /** 验证空白、超长、首尾空格与包含控制字符的 Manifest meta-data 自动回退为默认构建标识。 */
    @Test
    fun fallsBackToDefaultWhenManifestBuildIdIsInvalid() {
        val invalidValues = listOf(
            "",
            "   ",
            " leading-space",
            "trailing-space ",
            "\u3000fullwidth-space",
            "line\nbreak",
            "tab\tchar",
            "null\u0000char",
            "a".repeat(ApplicationMetadataResolver.MAX_BUILD_ID_LENGTH + 1),
        )
        for (invalid in invalidValues) {
            val metadata = ApplicationMetadataResolver.fromValues(
                packageName = "com.shanshui.performance",
                versionName = "1.0.0",
                versionCode = 5,
                manifestBuildId = invalid,
            )
            assertNull("非法值应被忽略: $invalid", metadata.manifestBuildId)
            assertEquals("1.0.0-5", PerformanceEventContextFactory.resolveBuildId(metadata))
        }

        // 恰好达到 256 字符边界且无首尾空白与控制字符的合法值应被完整保留。
        val maxValid = "b".repeat(ApplicationMetadataResolver.MAX_BUILD_ID_LENGTH)
        val validMetadata = ApplicationMetadataResolver.fromValues(
            packageName = "com.shanshui.performance",
            versionName = "1.0.0",
            versionCode = 5,
            manifestBuildId = maxValid,
        )
        assertEquals(maxValid, validMetadata.manifestBuildId)
        assertEquals(maxValid, PerformanceEventContextFactory.resolveBuildId(validMetadata))
    }

    /** 验证 API 33+ 与旧版 API 读取路径选择，以及 PackageManager 异常时安全降级为空。 */
    @Test
    fun selectsApiCompatibleMetaDataReaderAndHandlesExceptionsSafely() {
        var modernCalled = false
        var legacyCalled = false
        val modernResult = ApplicationMetadataResolver.resolveRawManifestBuildId(
            apiLevel = 33,
            modernReader = {
                modernCalled = true
                "modern-build-id"
            },
            legacyReader = {
                legacyCalled = true
                "legacy-build-id"
            },
        )
        assertEquals("modern-build-id", modernResult)
        assertEquals(true, modernCalled)
        assertEquals(false, legacyCalled)

        modernCalled = false
        legacyCalled = false
        val legacyResult = ApplicationMetadataResolver.resolveRawManifestBuildId(
            apiLevel = 31,
            modernReader = {
                modernCalled = true
                "modern-build-id"
            },
            legacyReader = {
                legacyCalled = true
                "legacy-build-id"
            },
        )
        assertEquals("legacy-build-id", legacyResult)
        assertEquals(false, modernCalled)
        assertEquals(true, legacyCalled)

        val failedResult = ApplicationMetadataResolver.resolveRawManifestBuildId(
            apiLevel = 33,
            modernReader = { throw SecurityException("denied") },
            legacyReader = { "should-not-run" },
        )
        assertNull(failedResult)
    }
}
