package com.shanshui.performance.gradle

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Flow

/**
 * 基于 JDK 11+ 标准 `java.net.http.HttpClient` 的流式 multipart 符号表上传客户端。
 * 不引入第三方网络库，避免污染宿主 Gradle buildscript 类路径，且上传大型 SO ZIP 时不在堆内存整包缓冲。
 */
internal class SymbolUploadHttpClient(
    /** 建连超时（秒）。 */
    connectTimeoutSeconds: Long = PerformanceSymbolUploadExtension.DEFAULT_CONNECT_TIMEOUT_SECONDS,
    /** 单次请求超时（秒）。 */
    private val requestTimeoutSeconds: Long = PerformanceSymbolUploadExtension.DEFAULT_REQUEST_TIMEOUT_SECONDS,
    /** 503 与瞬时网络错误的最大重试次数（有界）。 */
    private val maxRetries: Int = PerformanceSymbolUploadExtension.DEFAULT_MAX_RETRIES,
    /** 重试等待钩子，默认使用 `Thread.sleep`，测试中可注入无阻塞桩实现。 */
    private val sleeper: (Long) -> Unit = { millis -> Thread.sleep(millis) },
    /** 日志回调，调用方负责接入 Gradle Logger。 */
    private val infoLogger: (String) -> Unit = {},
    /** 告警日志回调。 */
    private val warnLogger: (String) -> Unit = {},
) {

    /** 复用的标准 JDK HTTP 客户端。 */
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds.coerceAtLeast(1L)))
        .build()

    /** 单次上传执行结果模型。 */
    data class UploadOutcome(
        /** 是否上传成功（含首次创建 201 与同内容幂等 200）。 */
        val success: Boolean,
        /** 服务端返回 HTTP 状态码；网络传输失败时为 null。 */
        val statusCode: Int?,
        /** 服务端错误码或网络异常类型。 */
        val errorCode: String?,
        /** 已脱敏的错误或结果摘要。 */
        val message: String,
        /** 实际发起的请求次数（含重试）。 */
        val attempts: Int,
        /** 是否为同内容幂等命中（HTTP 200 且非新建）。 */
        val idempotent: Boolean = false,
    )

    /**
     * 流式上传构建专用 R8 `mapping.txt` 至 `POST /ingest/v1/symbols`。
     *
     * @param baseUrl 已规范化的服务端基础地址。
     * @param appKey 认证凭据 `X-App-Key`（严禁记录到日志）。
     * @param packageName 应用包名。
     * @param appVersion 应用版本名。
     * @param buildId 非空构建标识。
     * @param mappingFile 本地 `mapping.txt` 路径。
     * @return 上传结果。
     */
    fun uploadMapping(
        baseUrl: String,
        appKey: String,
        packageName: String,
        appVersion: String,
        buildId: String,
        mappingFile: Path,
    ): UploadOutcome {
        val endpoint = URI.create("$baseUrl/ingest/v1/symbols")
        val fields = linkedMapOf(
            "packageName" to packageName,
            "appVersion" to appVersion,
            "buildId" to buildId,
        )
        return executeWithRetry(
            artifactLabel = "mapping.txt",
            endpoint = endpoint,
            appKey = appKey,
            fields = fields,
            filePath = mappingFile,
            fileContentType = "text/plain; charset=utf-8",
        )
    }

    /**
     * 流式上传 AGP `native-debug-symbols.zip` 至 `POST /ingest/v1/symbols/native-batches`。
     * 不附带应用 `buildId` 及任何覆盖确认参数。
     *
     * @param baseUrl 已规范化的服务端基础地址。
     * @param appKey 认证凭据 `X-App-Key`（严禁记录到日志）。
     * @param packageName 应用包名。
     * @param appVersion 应用版本名。
     * @param nativeSymbolsZip 本地 `native-debug-symbols.zip` 路径。
     * @return 上传结果。
     */
    fun uploadNativeSymbols(
        baseUrl: String,
        appKey: String,
        packageName: String,
        appVersion: String,
        nativeSymbolsZip: Path,
    ): UploadOutcome {
        val endpoint = URI.create("$baseUrl/ingest/v1/symbols/native-batches")
        val fields = linkedMapOf(
            "packageName" to packageName,
            "appVersion" to appVersion,
        )
        return executeWithRetry(
            artifactLabel = "native-debug-symbols.zip",
            endpoint = endpoint,
            appKey = appKey,
            fields = fields,
            filePath = nativeSymbolsZip,
            fileContentType = "application/zip",
        )
    }

    /** 执行有界重试的流式 multipart 上传，仅对 503 与瞬时网络异常重试。 */
    private fun executeWithRetry(
        artifactLabel: String,
        endpoint: URI,
        appKey: String,
        fields: Map<String, String>,
        filePath: Path,
        fileContentType: String,
    ): UploadOutcome {
        val totalAttempts = maxRetries + 1
        val fileSize = Files.size(filePath)
        val fileName = filePath.fileName.toString()

        for (attempt in 1..totalAttempts) {
            val boundary = "----ApmSymbolUpload${UUID.randomUUID().toString().replace("-", "")}"
            val prefixBytes = buildMultipartPrefix(boundary, fields, fileName, fileContentType)
            val suffixBytes = "\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8)
            val bodyPublisher = StreamingMultipartBodyPublisher(prefixBytes, filePath, fileSize, suffixBytes)

            try {
                // JDK 的请求头校验异常可能包含原始凭据，禁止把异常消息或原因传给 Gradle。
                val request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(requestTimeoutSeconds.coerceAtLeast(5L)))
                    .header("X-App-Key", appKey)
                    .header("Content-Type", "multipart/form-data; boundary=$boundary")
                    .POST(bodyPublisher)
                    .build()
                infoLogger(
                    "[PerformanceSymbolUpload] 开始上传 $artifactLabel（大小=${fileSize}B，第 $attempt/$totalAttempts 次尝试）-> ${endpoint.path}",
                )
                val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                val status = response.statusCode()
                val body = response.body().orEmpty()

                if (status in 200..299) {
                    val idempotent = status == 200
                    val action = if (status == 201) "首次登记成功" else "同内容幂等确认成功"
                    return UploadOutcome(
                        success = true,
                        statusCode = status,
                        errorCode = null,
                        message = "$artifactLabel $action（HTTP $status）",
                        attempts = attempt,
                        idempotent = idempotent,
                    )
                }

                val parsedCode = extractJsonString(body, "code")
                    ?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,63}")) && !it.contains(appKey) }
                    ?: "HTTP_$status"
                // 不转发服务端自由文本，避免响应回显部分凭据。
                val parsedMessage = "服务端返回 HTTP $status"
                if (status == 503 && attempt < totalAttempts) {
                    val delaySeconds = parseRetryAfterSeconds(response.headers().firstValue("Retry-After").orElse(null))
                        ?: defaultBackoffSeconds(attempt)
                    warnLogger(
                        "[PerformanceSymbolUpload] 上传 $artifactLabel 收到 503 ($parsedCode)，将在 ${delaySeconds}s 后进行第 ${attempt + 1}/$totalAttempts 次重试",
                    )
                    sleeper(delaySeconds * 1000L)
                    continue
                }

                return UploadOutcome(
                    success = false,
                    statusCode = status,
                    errorCode = parsedCode,
                    message = parsedMessage,
                    attempts = attempt,
                )
            } catch (_: IllegalArgumentException) {
                return UploadOutcome(false, null, "INVALID_REQUEST", "请检查服务地址和凭据格式", attempt - 1)
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                return UploadOutcome(
                    success = false,
                    statusCode = null,
                    errorCode = "INTERRUPTED",
                    message = "上传任务被中断",
                    attempts = attempt,
                )
            } catch (ex: IOException) {
                val safeError = SymbolUploadConfigValidator.redact(
                    "${ex.javaClass.simpleName}: ${ex.message.orEmpty()}",
                    appKey,
                )
                if (attempt < totalAttempts) {
                    val delaySeconds = defaultBackoffSeconds(attempt)
                    warnLogger(
                        "[PerformanceSymbolUpload] 上传 $artifactLabel 发生网络异常（$safeError），将在 ${delaySeconds}s 后进行第 ${attempt + 1}/$totalAttempts 次重试",
                    )
                    try {
                        sleeper(delaySeconds * 1000L)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return UploadOutcome(
                            success = false,
                            statusCode = null,
                            errorCode = "INTERRUPTED",
                            message = "上传重试等待被中断",
                            attempts = attempt,
                        )
                    }
                    continue
                }
                return UploadOutcome(
                    success = false,
                    statusCode = null,
                    errorCode = "NETWORK_ERROR",
                    message = safeError,
                    attempts = attempt,
                )
            }
        }

        return UploadOutcome(
            success = false,
            statusCode = null,
            errorCode = "RETRY_EXHAUSTED",
            message = "重试次数已耗尽",
            attempts = totalAttempts,
        )
    }

    /** 构造 multipart 前置文本字段与文件头部字节。 */
    private fun buildMultipartPrefix(
        boundary: String,
        fields: Map<String, String>,
        fileName: String,
        fileContentType: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, value) in fields) {
            out.write("--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
            out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            out.write(value.toByteArray(StandardCharsets.UTF_8))
            out.write("\r\n".toByteArray(StandardCharsets.UTF_8))
        }
        val safeFileName = fileName.replace("\"", "_")
        out.write("--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
        out.write(
            "Content-Disposition: form-data; name=\"file\"; filename=\"$safeFileName\"\r\n"
                .toByteArray(StandardCharsets.UTF_8),
        )
        out.write("Content-Type: $fileContentType\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
        return out.toByteArray()
    }

    /**
     * 固定长度的流式 multipart `BodyPublisher`，在不整包读入堆内存的前提下向服务端提供精确 Content-Length。
     */
    private class StreamingMultipartBodyPublisher(
        /** 文本字段与文件头字节。 */
        private val prefix: ByteArray,
        /** 待流式读取的本地符号文件路径。 */
        private val filePath: Path,
        /** 本地符号文件字节长度。 */
        private val fileSize: Long,
        /** multipart 结束边界字节。 */
        private val suffix: ByteArray,
    ) : HttpRequest.BodyPublisher {

        /** 返回完整请求正文精确字节数。 */
        override fun contentLength(): Long = prefix.size.toLong() + fileSize + suffix.size.toLong()

        /** 委托 JDK `ofInputStream` 以背压方式分段读取本地文件流。 */
        override fun subscribe(subscriber: Flow.Subscriber<in ByteBuffer>) {
            val delegate = HttpRequest.BodyPublishers.ofInputStream {
                val streams = listOf<InputStream>(
                    ByteArrayInputStream(prefix),
                    Files.newInputStream(filePath),
                    ByteArrayInputStream(suffix),
                )
                SequenceInputStream(Collections.enumeration(streams))
            }
            delegate.subscribe(subscriber)
        }
    }

    /** 辅助解析服务端响应及退避策略的静态方法。 */
    companion object {
        /** 单次 Retry-After 最大等待上限（秒），防止异常响应头长时间阻塞构建。 */
        const val MAX_RETRY_AFTER_SECONDS: Long = 30L

        /** 解析整数秒格式的 Retry-After 响应头，并裁剪至 `1..30` 秒有界范围。 */
        internal fun parseRetryAfterSeconds(rawHeader: String?): Long? {
            val seconds = rawHeader?.trim()?.toLongOrNull() ?: return null
            return seconds.coerceIn(1L, MAX_RETRY_AFTER_SECONDS)
        }

        /** 计算默认指数退避等待秒数（1s, 2s, 4s... 上限 30s）。 */
        internal fun defaultBackoffSeconds(attempt: Int): Long {
            val shift = (attempt - 1).coerceIn(0, 4)
            return (1L shl shift).coerceAtMost(MAX_RETRY_AFTER_SECONDS)
        }

        /** 从简单扁平 JSON 响应体中提取指定字符串字段（不引入外部 JSON 依赖）。 */
        internal fun extractJsonString(json: String, field: String): String? {
            val pattern = Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            val raw = pattern.find(json)?.groupValues?.getOrNull(1) ?: return null
            return raw.replace("\\\"", "\"").replace("\\\\", "\\")
        }

        /** 根据 HTTP 状态码与错误码生成排查指引。 */
        fun troubleshootingHint(statusCode: Int?, errorCode: String?): String {
            return when (statusCode) {
                401 -> "请检查 performanceSymbolUpload.appKey 是否有效且未过期。"
                403 -> "请核对当前构建变体的 applicationId 与该 X-App-Key 在控制台绑定的包名是否完全一致。"
                409 -> "服务端已存在同身份但内容不同的符号文件（构建上传禁止覆盖）；请避免复用旧 buildId 或在控制台人工确认替换。"
                400 -> "请检查 appVersion、buildId 与 multipart 参数格式是否符合服务端要求（错误码：$errorCode）。"
                413 -> "符号文件超过服务端单文件大小预算，请检查构建产物大小。"
                422 -> "符号文件内容未通过格式校验（R8 mapping 或 ELF GNU Build ID / 调试符号不合法）。"
                503 -> "服务端符号接收通道暂忙或存储暂不可用，可稍后单独重跑上传任务。"
                else -> "请检查服务端地址连通性与网络状态后重试。"
            }
        }
    }
}
