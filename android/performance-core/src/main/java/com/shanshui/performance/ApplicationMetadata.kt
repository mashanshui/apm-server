package com.shanshui.performance

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.RequiresApi

/** Application 中可复用的版本、包信息与构建注入元数据，供所有功能共享。 */
data class ApplicationMetadata(
    /** 当前应用包名。 */
    val packageName: String,
    /** 当前应用版本名。 */
    val versionName: String,
    /** 当前应用版本号。 */
    val versionCode: Int,
    /** 构建插件通过 AndroidManifest meta-data 注入的构建标识；未注入或非法时为空。 */
    val manifestBuildId: String? = null,
) {
    /** 根据既有协议生成默认构建标识。 */
    val defaultBuildId: String
        get() = "$versionName-$versionCode"

    /**
     * 按“显式配置 > Manifest 注入值 > defaultBuildId”优先级解析运行时构建标识。
     *
     * @param explicitBuildId 宿主代码显式传入的 buildId，可为空。
     * @return 解析后的非空构建标识。
     */
    fun resolveBuildId(explicitBuildId: String?): String {
        return explicitBuildId?.takeIf { it.isNotBlank() }
            ?: manifestBuildId
            ?: defaultBuildId
    }
}

/** 从 Android Application 解析共享应用元数据与 Manifest 注入的构建标识。 */
object ApplicationMetadataResolver {

    /** 日志标签。 */
    private const val TAG = "AppMetadataResolver"

    /** AndroidManifest 中由 Gradle 插件注入构建标识使用的 meta-data 键名。 */
    const val MANIFEST_BUILD_ID_META_DATA_KEY: String = "com.shanshui.performance.BUILD_ID"

    /** 协议允许的构建标识最大长度。 */
    const val MAX_BUILD_ID_LENGTH: Int = 256

    /**
     * 读取当前应用包信息及 Manifest 注入的 BUILD_ID，并转换为稳定的 SDK 元数据。
     *
     * @param application 当前宿主 Application 实例。
     * @return 解析完成的共享应用元数据。
     */
    fun resolve(application: Application): ApplicationMetadata {
        val packageName = application.packageName.trim()
        require(packageName.isNotEmpty()) { "application packageName must not be blank" }
        val packageManager = application.packageManager
        val packageInfo = getPackageInfo(packageManager, packageName)
        val versionName = packageInfo.versionName.orEmpty().ifBlank { "unknown" }
        val versionCode = packageVersionCode(packageInfo)
        // API 分支与异常降级统一由经过单元测试的入口处理。
        @android.annotation.SuppressLint("NewApi")
        val rawManifestBuildId = resolveRawManifestBuildId(
            apiLevel = Build.VERSION.SDK_INT,
            modernReader = { readModernMetaDataBuildId(packageManager, packageName) },
            legacyReader = { readLegacyMetaDataBuildId(packageManager, packageName) },
        )
        return fromValues(
            packageName = packageName,
            versionName = versionName,
            versionCode = versionCode,
            manifestBuildId = rawManifestBuildId,
        )
    }

    /**
     * 纯值解析入口，便于 JVM 单元测试覆盖版本派生、Manifest buildId 校验及回退规则。
     *
     * @param packageName 应用包名。
     * @param versionName 应用版本名。
     * @param versionCode 应用版本号。
     * @param manifestBuildId 可选的 Manifest 原始注入值；非法值会自动忽略并回退为空。
     * @return 解析完成的共享应用元数据。
     */
    fun fromValues(
        packageName: String,
        versionName: String,
        versionCode: Long,
        manifestBuildId: String? = null,
    ): ApplicationMetadata {
        require(packageName.isNotBlank()) { "application packageName must not be blank" }
        require(versionName.isNotBlank()) { "application versionName must not be blank" }
        require(versionCode in 0..Int.MAX_VALUE) {
            "application versionCode must be between 0 and ${Int.MAX_VALUE}"
        }
        val validatedManifestBuildId = validateManifestBuildId(manifestBuildId)
        if (manifestBuildId != null && validatedManifestBuildId == null) {
            safeLogWarn("Manifest 注入的 BUILD_ID 不符合协议约束，已忽略并回退默认构建标识")
        } else if (validatedManifestBuildId != null) {
            safeLogInfo("已解析 Manifest 注入的 BUILD_ID，长度=${validatedManifestBuildId.length}")
        }
        return ApplicationMetadata(
            packageName = packageName,
            versionName = versionName,
            versionCode = versionCode.toInt(),
            manifestBuildId = validatedManifestBuildId,
        )
    }

    /**
     * 校验 Manifest 注入的原始构建标识是否符合服务端与协议约束：
     * 非空、非纯空白、长度不超过 256、无首尾空白字符且不含控制字符。
     * 必须保留原值精确匹配，不得隐式裁剪。
     *
     * @param rawValue Manifest meta-data 原始值。
     * @return 校验通过返回原值，不合法或为空返回 null。
     */
    fun validateManifestBuildId(rawValue: String?): String? {
        if (rawValue == null || rawValue.isEmpty() || rawValue.length > MAX_BUILD_ID_LENGTH) {
            return null
        }
        val firstCodePoint = rawValue.codePointAt(0)
        val lastCodePoint = rawValue.codePointBefore(rawValue.length)
        if (isEdgeBlank(firstCodePoint) || isEdgeBlank(lastCodePoint)) {
            return null
        }
        var index = 0
        while (index < rawValue.length) {
            val codePoint = rawValue.codePointAt(index)
            if (Character.isISOControl(codePoint)) {
                return null
            }
            index += Character.charCount(codePoint)
        }
        return rawValue
    }

    /**
     * 按 Android API 版本选择对应的 PackageManager 读取路径，异常时安全降级为空。
     *
     * @param apiLevel 当前运行环境 API 级别。
     * @param modernReader API 33+ 的读取实现。
     * @param legacyReader API < 33 的读取实现。
     * @return 原始 meta-data 字符串值，读取失败或不存在时返回 null。
     */
    internal fun resolveRawManifestBuildId(
        apiLevel: Int,
        modernReader: () -> String?,
        legacyReader: () -> String?,
    ): String? {
        return runCatching {
            if (apiLevel >= Build.VERSION_CODES.TIRAMISU) {
                modernReader()
            } else {
                legacyReader()
            }
        }.onFailure {
            safeLogWarn("读取 Manifest BUILD_ID 失败，已降级为空: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    /** API 33+ 读取应用清单中的 BUILD_ID。 */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun readModernMetaDataBuildId(
        packageManager: PackageManager,
        packageName: String,
    ): String? {
        val info = packageManager.getApplicationInfo(
            packageName,
            PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
        )
        return readMetaDataBuildId(info)
    }

    /** API < 33 兼容路径读取应用清单中的 BUILD_ID。 */
    private fun readLegacyMetaDataBuildId(
        packageManager: PackageManager,
        packageName: String,
    ): String? {
        @Suppress("DEPRECATION")
        val info = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
        return readMetaDataBuildId(info)
    }

    /** 从 ApplicationInfo.metaData 读取构建标识，兼容字符串与数字字面量。 */
    private fun readMetaDataBuildId(applicationInfo: ApplicationInfo): String? {
        val metaData: Bundle = applicationInfo.metaData ?: return null
        if (!metaData.containsKey(MANIFEST_BUILD_ID_META_DATA_KEY)) {
            return null
        }
        val stringValue = metaData.getString(MANIFEST_BUILD_ID_META_DATA_KEY)
        if (stringValue != null) {
            return stringValue
        }
        @Suppress("DEPRECATION")
        return metaData.get(MANIFEST_BUILD_ID_META_DATA_KEY)?.toString()
    }

    /** 判断单个 Unicode 码点是否属于空白或空格分隔符。 */
    private fun isEdgeBlank(codePoint: Int): Boolean {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
    }

    /** 兼容旧版 Android 的 PackageInfo API。 */
    private fun getPackageInfo(
        packageManager: PackageManager,
        packageName: String,
    ): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
    }

    /** 从 PackageInfo 读取跨 Android 版本兼容的版本号。 */
    private fun packageVersionCode(packageInfo: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
    }

    /** 在 Android 运行时记录正常流程日志，JVM 单元测试无 android.util.Log 实现时静默跳过。 */
    private fun safeLogInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    /** 在 Android 运行时记录告警日志，JVM 单元测试无 android.util.Log 实现时静默跳过。 */
    private fun safeLogWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }
}
