package com.shanshui.performance.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import java.util.Properties

/**
 * 显式符号表上传任务（`upload<Variant>ApmSymbols`）。
 * 自动探测目标变体的 R8 `mapping.txt` 与 AGP `native-debug-symbols.zip` 并按协议上传；
 * 复用本次构建已生成的 `build-id.txt`，确保单独重跑时不生成与 APK 内不一致的新标识。
 */
abstract class UploadApmSymbolsTask : DefaultTask() {

    /** 目标构建变体名称。 */
    @get:Input
    abstract val variantName: Property<String>

    /** 服务端基础地址。 */
    @get:Input
    abstract val baseUrl: Property<String>

    /** 上报凭据 X-App-Key，声明为 Internal 避免被 Gradle 任务输入日志记录。 */
    @get:Internal
    abstract val appKey: Property<String>

    /** 最终上传失败时是否使任务失败。 */
    @get:Input
    abstract val failOnError: Property<Boolean>

    /** 是否探测并上传 R8 `mapping.txt`。 */
    @get:Input
    abstract val uploadMapping: Property<Boolean>

    /** 是否探测并上传 AGP `native-debug-symbols.zip`。 */
    @get:Input
    abstract val uploadNativeSymbols: Property<Boolean>

    /** 有界重试次数。 */
    @get:Input
    abstract val maxRetries: Property<Int>

    /** HTTP 建连超时（秒）。 */
    @get:Input
    abstract val connectTimeoutSeconds: Property<Long>

    /** 单次 HTTP 上传请求超时（秒）。 */
    @get:Input
    abstract val requestTimeoutSeconds: Property<Long>

    /** 成功打包后保存的 `build-id.txt` 路径（不引入对注入任务的强依赖，保证单独重跑复用同一 buildId）。 */
    @get:Internal
    abstract val buildIdFile: RegularFileProperty

    /** R8 `mapping.txt` 产物路径。 */
    @get:Internal
    abstract val mappingFile: RegularFileProperty

    /** AGP `native-debug-symbols.zip` 产物路径。 */
    @get:Internal
    abstract val nativeSymbolsZipFile: RegularFileProperty

    init {
        group = "publishing"
        // 上传属于外部副作用，每次显式或打包后触发均应实际执行校验/幂等上传。
        outputs.upToDateWhen { false }
    }

    /** 执行产物自动探测、流式上传与按 `failOnError` 策略的结果汇总。 */
    @TaskAction
    fun upload() {
        val variant = variantName.get()
        val capitalizedVariant = variant.replaceFirstChar { it.uppercaseChar() }
        val rerunCommand = "./gradlew $path"
        val strict = failOnError.get()
        val rawAppKey = appKey.orNull.orEmpty()

        val failures = mutableListOf<String>()
        val successes = mutableListOf<String>()

        if (rawAppKey.isEmpty() || rawAppKey.any { it.code !in 33..126 }) {
            handleFailures(
                failures = listOf("未配置有效 appKey 或包含非法字符（请在 performanceSymbolUpload.appKey 或 -P${PerformanceSymbolUploadExtension.PROP_APP_KEY} 中提供）"),
                rerunCommand = rerunCommand,
                strict = strict,
                appKey = rawAppKey,
            )
            return
        }

        val normalizedBaseUrl = try {
            SymbolUploadConfigValidator.normalizeBaseUrl(baseUrl.orNull)
        } catch (ex: IllegalArgumentException) {
            handleFailures(
                failures = listOf(ex.message ?: "baseUrl 配置无效"),
                rerunCommand = rerunCommand,
                strict = strict,
                appKey = rawAppKey,
            )
            return
        }

        val retries = try {
            SymbolUploadConfigValidator.validateMaxRetries(maxRetries.get())
        } catch (ex: IllegalArgumentException) {
            handleFailures(
                failures = listOf(ex.message ?: "maxRetries 配置无效"),
                rerunCommand = rerunCommand,
                strict = strict,
                appKey = rawAppKey,
            )
            return
        }

        // 只使用成功打包的标识，禁止用当前 DSL 的值推测旧包身份。
        val buildId = runCatching {
            BuildIdGenerator.validate(buildIdFile.get().asFile.readText(Charsets.UTF_8))
        }.getOrNull()
        if (buildId == null) {
            handleFailures(
                listOf("缺少有效的 build-id.txt，请先执行 assemble$capitalizedVariant 或 bundle$capitalizedVariant"),
                rerunCommand, strict, rawAppKey,
            )
            return
        }

        // 独立补传使用打包时的包名和版本，不随当前 Gradle 配置变化。
        val identity = Properties()
        val identityFile = buildIdFile.get().asFile.resolveSibling("identity.properties")
        val loaded = runCatching { identityFile.inputStream().use { identity.load(it) } }.isSuccess
        val packageName = identity.getProperty("packageName").orEmpty()
        val versionName = identity.getProperty("appVersion").orEmpty()
        if (!loaded || packageName.isBlank() || versionName.isBlank()) {
            handleFailures(
                listOf("无法读取变体 $variant 打包时的包名和版本，请检查 versionName 并重新打包"),
                rerunCommand, strict, rawAppKey,
            )
            return
        }

        val client = SymbolUploadHttpClient(
            connectTimeoutSeconds = connectTimeoutSeconds.get(),
            requestTimeoutSeconds = requestTimeoutSeconds.get(),
            maxRetries = retries,
            infoLogger = { msg -> logger.lifecycle(SymbolUploadConfigValidator.redact(msg, rawAppKey)) },
            warnLogger = { msg -> logger.warn(SymbolUploadConfigValidator.redact(msg, rawAppKey)) },
        )

        // 1. 探测并上传 R8 mapping.txt（必须携带本次构建的 buildId）。
        if (uploadMapping.get()) {
            val mapping = mappingFile.get().asFile
            if (!mapping.isFile || mapping.length() <= 0L) {
                logger.lifecycle(
                    "[PerformanceSymbolUpload] 变体 {} 未检测到有效 R8 mapping.txt（路径：{}），跳过 mapping 上传",
                    variant,
                    mapping.name,
                )
            } else {
                val outcome = client.uploadMapping(
                    baseUrl = normalizedBaseUrl,
                    appKey = rawAppKey,
                    packageName = packageName,
                    appVersion = versionName,
                    buildId = buildId,
                    mappingFile = mapping.toPath(),
                )
                if (outcome.success) {
                    val summary = "mapping.txt (buildId=$buildId): ${outcome.message}"
                    successes += summary
                    logger.lifecycle("[PerformanceSymbolUpload] 上传成功 - {}", summary)
                } else {
                    failures += formatFailure("mapping.txt", outcome)
                }
            }
        } else {
            logger.lifecycle("[PerformanceSymbolUpload] 变体 {} 已关闭 uploadMapping，跳过 mapping 上传", variant)
        }

        // 2. 探测并上传 AGP native-debug-symbols.zip（不附带应用 buildId）。
        if (uploadNativeSymbols.get()) {
            val nativeZip = nativeSymbolsZipFile.get().asFile
            if (!nativeZip.isFile || nativeZip.length() <= 0L) {
                logger.lifecycle(
                    "[PerformanceSymbolUpload] 变体 {} 未检测到有效 native-debug-symbols.zip（路径：{}），跳过原生符号包上传",
                    variant,
                    nativeZip.name,
                )
            } else {
                val outcome = client.uploadNativeSymbols(
                    baseUrl = normalizedBaseUrl,
                    appKey = rawAppKey,
                    packageName = packageName,
                    appVersion = versionName,
                    nativeSymbolsZip = nativeZip.toPath(),
                )
                if (outcome.success) {
                    val summary = "native-debug-symbols.zip: ${outcome.message}"
                    successes += summary
                    logger.lifecycle("[PerformanceSymbolUpload] 上传成功 - {}", summary)
                } else {
                    failures += formatFailure("native-debug-symbols.zip", outcome)
                }
            }
        } else {
            logger.lifecycle("[PerformanceSymbolUpload] 变体 {} 已关闭 uploadNativeSymbols，跳过原生符号包上传", variant)
        }

        if (failures.isNotEmpty()) {
            handleFailures(failures, rerunCommand, strict, rawAppKey)
            return
        }

        if (successes.isEmpty()) {
            logger.lifecycle(
                "[PerformanceSymbolUpload] 变体 {} 未发现需要上传的符号产物，任务已完成（无失败）",
                variant,
            )
        } else {
            logger.lifecycle(
                "[PerformanceSymbolUpload] 变体 {} 符号上传全部完成（共 {} 项）：{}",
                variant,
                successes.size,
                successes.joinToString("; "),
            )
        }
    }

    /** 构造单份产物的可读失败摘要与排查建议。 */
    private fun formatFailure(artifactLabel: String, outcome: SymbolUploadHttpClient.UploadOutcome): String {
        val statusText = outcome.statusCode?.let { "HTTP $it" } ?: "网络异常"
        val codeText = outcome.errorCode ?: "UNKNOWN"
        val hint = SymbolUploadHttpClient.troubleshootingHint(outcome.statusCode, outcome.errorCode)
        return "$artifactLabel 上传失败 [$statusText / $codeText，尝试 ${outcome.attempts} 次]：${outcome.message}。排查建议：$hint"
    }

    /** 根据 `failOnError` 策略输出醒目脱敏告警或抛出异常阻断构建。 */
    private fun handleFailures(
        failures: List<String>,
        rerunCommand: String,
        strict: Boolean,
        appKey: String,
    ) {
        val rawReport = buildString {
            appendLine("[PerformanceSymbolUpload] 符号表上传未完成：")
            failures.forEach { appendLine("  - $it") }
            append("  手动重跑命令：$rerunCommand")
        }
        val safeReport = SymbolUploadConfigValidator.redact(rawReport, appKey)
        if (strict) {
            logger.error(safeReport)
            throw GradleException(safeReport)
        } else {
            logger.warn("============================================================")
            logger.warn(safeReport)
            logger.warn("当前 failOnError=false，本次打包产物不受影响；如需强卡点请启用 failOnError=true。")
            logger.warn("============================================================")
        }
    }
}
