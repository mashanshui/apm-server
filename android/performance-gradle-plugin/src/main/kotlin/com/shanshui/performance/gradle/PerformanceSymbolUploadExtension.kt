package com.shanshui.performance.gradle

import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import java.net.URI
import javax.inject.Inject

/**
 * 宿主 Android 工程配置符号表自动上传插件使用的 DSL 扩展（`performanceSymbolUpload`）。
 * 只需提供已有 `appKey`（及可选服务地址和开关），无需重复配置 `appId` 或 `packageName`。
 */
abstract class PerformanceSymbolUploadExtension @Inject constructor(objects: ObjectFactory) {

    /** 应用上报凭据 X-App-Key，严禁输出至任何构建日志或异常文本。 */
    val appKey: Property<String> = objects.property(String::class.java)

    /** APM 服务端基础地址，默认对齐 SDK 默认地址，支持通过配置或属性覆盖。 */
    val baseUrl: Property<String> = objects.property(String::class.java)
        .convention(DEFAULT_BASE_URL)

    /** 全局显式启停开关；未设置时按变体默认策略 `!debuggable` 自动决策。 */
    val enabled: Property<Boolean> = objects.property(Boolean::class.java)

    /** 显式启用的变体名称集合（例如在需要调试上传链路时单独开启 `debug`）。 */
    val enabledVariants: SetProperty<String> = objects.setProperty(String::class.java)
        .convention(emptySet())

    /** 打包（assemble / bundle）完成后是否自动触发符号上传，默认开启。 */
    val autoUpload: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /** 最终上传失败时是否阻断构建；默认 false（输出醒目告警不中断打包）。 */
    val failOnError: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(false)

    /** 是否自动探测并上传 R8 `mapping.txt`，默认开启。 */
    val uploadMapping: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /** 是否自动探测并上传 AGP `native-debug-symbols.zip`，默认开启。 */
    val uploadNativeSymbols: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /** 可选固定构建标识；留空时由插件为每次启用变体的构建自动生成。 */
    val buildId: Property<String> = objects.property(String::class.java)

    /** 遇到 503 或瞬时网络故障时的最大重试次数（默认 2，合法范围 0..5）。 */
    val maxRetries: Property<Int> = objects.property(Int::class.java)
        .convention(DEFAULT_MAX_RETRIES)

    /** HTTP 建连超时时间（秒），默认 15 秒。 */
    val connectTimeoutSeconds: Property<Long> = objects.property(Long::class.java)
        .convention(DEFAULT_CONNECT_TIMEOUT_SECONDS)

    /** 单次 HTTP 上传请求超时时间（秒），默认 120 秒以支持大型 SO ZIP 流式传输。 */
    val requestTimeoutSeconds: Property<Long> = objects.property(Long::class.java)
        .convention(DEFAULT_REQUEST_TIMEOUT_SECONDS)

    /** 插件默认配置与 Gradle 属性键常量。 */
    companion object {
        /** DSL 扩展注册名。 */
        const val EXTENSION_NAME: String = "performanceSymbolUpload"

        /** 默认服务端基础地址，与 Android SDK `ServiceConfig.DEFAULT_BASE_URL` 保持一致。 */
        const val DEFAULT_BASE_URL: String = "http://10.0.2.2:8080"

        /** 默认最大重试次数。 */
        const val DEFAULT_MAX_RETRIES: Int = 2

        /** 允许配置的最大重试次数上限，避免无限阻塞构建。 */
        const val MAX_ALLOWED_RETRIES: Int = 5

        /** 默认建连超时（秒）。 */
        const val DEFAULT_CONNECT_TIMEOUT_SECONDS: Long = 15L

        /** 默认请求超时（秒）。 */
        const val DEFAULT_REQUEST_TIMEOUT_SECONDS: Long = 120L

        /** Gradle 属性键：覆盖插件全局启停。 */
        const val PROP_ENABLED: String = "performance.symbolUpload.enabled"

        /** Gradle 属性键：覆盖打包后是否自动上传。 */
        const val PROP_AUTO_UPLOAD: String = "performance.symbolUpload.autoUpload"

        /** Gradle 属性键：覆盖失败是否阻断构建。 */
        const val PROP_FAIL_ON_ERROR: String = "performance.symbolUpload.failOnError"

        /** Gradle 属性键：可选注入 appKey。 */
        const val PROP_APP_KEY: String = "performance.symbolUpload.appKey"

        /** Gradle 属性键：可选覆盖 baseUrl。 */
        const val PROP_BASE_URL: String = "performance.symbolUpload.baseUrl"
    }
}

/** 插件配置解析、参数校验与日志脱敏工具。 */
internal object SymbolUploadConfigValidator {

    /**
     * 校验并规范化服务端基础地址，必须为无 query/fragment 的合法 http(s) URL。
     *
     * @param rawBaseUrl 原始地址。
     * @return 去除末尾斜杠后的规范地址。
     */
    fun normalizeBaseUrl(rawBaseUrl: String?): String {
        val trimmed = rawBaseUrl?.trim().orEmpty()
        require(trimmed.isNotEmpty()) { "performanceSymbolUpload.baseUrl 不能为空" }
        val uri = try {
            URI(trimmed)
        } catch (ex: Exception) {
            throw IllegalArgumentException("performanceSymbolUpload.baseUrl 不是合法的 URL: $trimmed", ex)
        }
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") {
            "performanceSymbolUpload.baseUrl 仅支持 http 或 https 协议"
        }
        require(!uri.host.isNullOrBlank()) {
            "performanceSymbolUpload.baseUrl 必须包含有效主机名"
        }
        require(uri.rawQuery == null && uri.rawFragment == null) {
            "performanceSymbolUpload.baseUrl 不允许包含 query 参数或 fragment"
        }
        return trimmed.trimEnd('/')
    }

    /**
     * 校验重试次数处于有界范围内（0..5）。
     *
     * @param maxRetries 配置的最大重试次数。
     * @return 校验通过的重试次数。
     */
    fun validateMaxRetries(maxRetries: Int): Int {
        require(maxRetries in 0..PerformanceSymbolUploadExtension.MAX_ALLOWED_RETRIES) {
            "performanceSymbolUpload.maxRetries 必须在 0..${PerformanceSymbolUploadExtension.MAX_ALLOWED_RETRIES} 之间，当前为 $maxRetries"
        }
        return maxRetries
    }

    /**
     * 校验布尔型 Gradle 属性，拒绝拼写错误的非法值。
     *
     * @param propertyName 属性名称。
     * @param rawValue 属性原始字符串值。
     * @return 解析后的布尔值；输入为空返回 null。
     */
    fun parseOptionalBooleanProperty(propertyName: String, rawValue: String?): Boolean? {
        if (rawValue == null) {
            return null
        }
        val normalized = rawValue.trim().lowercase()
        return when (normalized) {
            "" -> null
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException(
                "Gradle 属性 -P$propertyName 必须为 true 或 false，当前为: $rawValue",
            )
        }
    }

    /**
     * 判断指定变体是否启用插件能力。
     * 优先级：Gradle 属性 `enabled` > DSL `enabled` > `enabledVariants` 显式白名单 > `!debuggable`。
     *
     * @param variantName 变体名（如 debug / release）。
     * @param debuggable 变体是否可调试。
     * @param propertyEnabled Gradle 属性显式覆盖值。
     * @param extensionEnabled DSL 全局显式开关值。
     * @param enabledVariants DSL 显式启用的变体集合。
     * @return 是否对该变体启用 buildId 注入与符号上传。
     */
    fun isVariantEnabled(
        variantName: String,
        debuggable: Boolean,
        propertyEnabled: Boolean?,
        extensionEnabled: Boolean?,
        enabledVariants: Set<String>,
    ): Boolean {
        if (propertyEnabled != null) {
            return propertyEnabled
        }
        if (extensionEnabled != null) {
            return extensionEnabled
        }
        if (variantName in enabledVariants) {
            return true
        }
        return !debuggable
    }

    /**
     * 脱敏文本中的 appKey，确保任何日志输出或异常消息都不泄漏凭据。
     *
     * @param text 原始消息文本。
     * @param appKey 待隐藏的凭据。
     * @return 脱敏后的安全文本。
     */
    fun redact(text: String, appKey: String?): String {
        val secret = appKey?.trim().orEmpty()
        if (secret.isEmpty()) {
            return text
        }
        return text.replace(secret, "<redacted>")
    }
}
