package com.shanshui.performance.gradle

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

/** 插件配置校验、buildId 生成与 Manifest 注入、以及流式 HTTP 上传与重试单元测试。 */
class SymbolUploadUnitTest {

    /** 临时测试目录。 */
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** 验证 baseUrl、maxRetries、变体开关优先级与日志脱敏规则。 */
    @Test
    fun validatesConfigurationAndRedactsAppKey() {
        assertEquals("http://127.0.0.1:8080", SymbolUploadConfigValidator.normalizeBaseUrl("http://127.0.0.1:8080/"))
        assertEquals("https://apm.example.com/prefix", SymbolUploadConfigValidator.normalizeBaseUrl(" https://apm.example.com/prefix/// "))

        assertThrows(IllegalArgumentException::class.java) { SymbolUploadConfigValidator.normalizeBaseUrl("") }
        assertThrows(IllegalArgumentException::class.java) { SymbolUploadConfigValidator.normalizeBaseUrl("ftp://example.com") }
        assertThrows(IllegalArgumentException::class.java) { SymbolUploadConfigValidator.normalizeBaseUrl("https://example.com?token=1") }
        assertThrows(IllegalArgumentException::class.java) { SymbolUploadConfigValidator.normalizeBaseUrl("https://example.com#frag") }

        assertEquals(0, SymbolUploadConfigValidator.validateMaxRetries(0))
        assertEquals(5, SymbolUploadConfigValidator.validateMaxRetries(5))
        assertThrows(IllegalArgumentException::class.java) { SymbolUploadConfigValidator.validateMaxRetries(-1) }
        assertThrows(IllegalArgumentException::class.java) { SymbolUploadConfigValidator.validateMaxRetries(6) }

        // 变体默认策略：非 debuggable 启用，debuggable 跳过，支持属性/DSL/白名单覆盖。
        assertTrue(SymbolUploadConfigValidator.isVariantEnabled("release", false, null, null, emptySet()))
        assertFalse(SymbolUploadConfigValidator.isVariantEnabled("debug", true, null, null, emptySet()))
        assertTrue(SymbolUploadConfigValidator.isVariantEnabled("debug", true, null, null, setOf("debug")))
        assertFalse(SymbolUploadConfigValidator.isVariantEnabled("release", false, false, true, setOf("release")))
        assertTrue(SymbolUploadConfigValidator.isVariantEnabled("debug", true, true, false, emptySet()))

        // 脱敏必须隐藏完整 appKey。
        val redacted = SymbolUploadConfigValidator.redact("认证失败 key=sk_secret_123456", "sk_secret_123456")
        assertFalse(redacted.contains("sk_secret_123456"))
        assertTrue(redacted.contains("<redacted>"))
    }

    /** 验证 buildId 格式、超长版本裁剪、Manifest 注入以及重复注入原地更新。 */
    @Test
    fun generatesValidBuildIdAndInjectsIntoManifestWithoutDuplicates() {
        val fixedClock = Clock.fixed(Instant.parse("2026-12-26T09:30:45.123Z"), ZoneOffset.UTC)
        val generated = BuildIdGenerator.generate(
            versionName = "2.5.0",
            versionCode = 42,
            clock = fixedClock,
            randomSuffix = "1a2b3c4d",
        )
        assertEquals("2.5.0-42-20261226093045123-1a2b3c4d", generated)

        val longGenerated = BuildIdGenerator.generate(
            versionName = "v".repeat(300),
            versionCode = 9,
            clock = fixedClock,
            randomSuffix = "deadbeef",
        )
        assertTrue(longGenerated.length <= BuildIdGenerator.MAX_BUILD_ID_LENGTH)
        assertTrue(longGenerated.endsWith("-9-20261226093045123-deadbeef"))

        val inputManifest = tempFolder.newFile("AndroidManifest.xml")
        inputManifest.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.demo">
                <application android:label="Demo">
                    <meta-data android:name="other.key" android:value="keep-me" />
                </application>
            </manifest>
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )
        val firstOutput = tempFolder.newFile("merged-1.xml")
        BuildIdGenerator.injectIntoManifest(inputManifest, firstOutput, generated)
        val firstXml = firstOutput.readText(StandardCharsets.UTF_8)
        assertTrue(firstXml.contains(BuildIdGenerator.MANIFEST_META_DATA_NAME))
        assertTrue(firstXml.contains(generated))
        assertTrue(firstXml.contains("other.key"))

        // 再次注入应更新已有节点而不是追加重复的 meta-data。
        val secondOutput = tempFolder.newFile("merged-2.xml")
        BuildIdGenerator.injectIntoManifest(firstOutput, secondOutput, "custom-build-2")
        val secondXml = secondOutput.readText(StandardCharsets.UTF_8)
        assertTrue(secondXml.contains("custom-build-2"))
        assertFalse(secondXml.contains(generated))
        assertEquals(
            1,
            Regex(Regex.escape(BuildIdGenerator.MANIFEST_META_DATA_NAME)).findAll(secondXml).count(),
        )
    }

    /** 验证流式 multipart 上传、503 Retry-After 有界重试、不可重试错误立即停止与错误消息脱敏。 */
    @Test
    fun uploadsMultipartWithBoundedRetryAndRedactsErrors() {
        val secretKey = "ak_live_super_secret_token_999"
        val mappingRequests = AtomicInteger(0)
        val nativeRequests = AtomicInteger(0)
        var lastMappingBody = ""
        var lastNativeBody = ""
        var lastAuthHeader: String? = null
        var mappingStatusSequence = mutableListOf(503, 201)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ingest/v1/symbols") { exchange ->
            val count = mappingRequests.incrementAndGet()
            lastAuthHeader = exchange.requestHeaders.getFirst("X-App-Key")
            lastMappingBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val status = if (count <= mappingStatusSequence.size) mappingStatusSequence[count - 1] else 200
            val responseBody = when (status) {
                503 -> """{"code":"SYMBOL_STORE_UNAVAILABLE","message":"busy"}"""
                409 -> """{"code":"SYMBOL_CONFLICT","message":"conflict with $secretKey"}"""
                401 -> """{"code":"INVALID_APP_KEY","message":"bad key $secretKey"}"""
                else -> """{"symbolId":"s-1","revision":1,"uploadSource":"BUILD_PLUGIN"}"""
            }
            if (status == 503) {
                exchange.responseHeaders.add("Retry-After", "4")
            }
            val bytes = responseBody.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/ingest/v1/symbols/native-batches") { exchange ->
            nativeRequests.incrementAndGet()
            lastNativeBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val bytes = """{"createdCount":1,"replacedCount":0,"unchangedCount":0,"items":[]}""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(201, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val sleptMillis = mutableListOf<Long>()
            val logs = mutableListOf<String>()
            val client = SymbolUploadHttpClient(
                maxRetries = 2,
                sleeper = { sleptMillis += it },
                infoLogger = { logs += it },
                warnLogger = { logs += it },
            )

            val mappingFile = tempFolder.newFile("mapping.txt").toPath()
            Files.writeString(mappingFile, "com.example.App -> a:\n")
            val nativeFile = tempFolder.newFile("native-debug-symbols.zip").toPath()
            Files.write(nativeFile, byteArrayOf(0x50, 0x4b, 0x03, 0x04))

            // 1. 首次 503 带 Retry-After: 4，重试后 201 成功。
            val mappingOutcome = client.uploadMapping(
                baseUrl = baseUrl,
                appKey = secretKey,
                packageName = "com.example.demo",
                appVersion = "1.0.0",
                buildId = "1.0.0-1-abc",
                mappingFile = mappingFile,
            )
            assertTrue(mappingOutcome.success)
            assertEquals(201, mappingOutcome.statusCode)
            assertEquals(2, mappingOutcome.attempts)
            assertEquals(listOf(4_000L), sleptMillis)
            assertEquals(secretKey, lastAuthHeader)
            assertTrue(lastMappingBody.contains("name=\"packageName\""))
            assertTrue(lastMappingBody.contains("com.example.demo"))
            assertTrue(lastMappingBody.contains("name=\"buildId\""))
            assertTrue(lastMappingBody.contains("1.0.0-1-abc"))
            assertTrue(lastMappingBody.contains("com.example.App -> a:"))

            // 2. 原生符号包上传不携带 buildId。
            val nativeOutcome = client.uploadNativeSymbols(
                baseUrl = baseUrl,
                appKey = secretKey,
                packageName = "com.example.demo",
                appVersion = "1.0.0",
                nativeSymbolsZip = nativeFile,
            )
            assertTrue(nativeOutcome.success)
            assertEquals(1, nativeRequests.get())
            assertTrue(lastNativeBody.contains("name=\"packageName\""))
            assertTrue(lastNativeBody.contains("name=\"appVersion\""))
            assertFalse(lastNativeBody.contains("name=\"buildId\""))

            // 3. 409 与 401 不可重试错误立即终止（仅尝试 1 次），且响应中的 appKey 必须被脱敏。
            for (nonRetryStatus in listOf(409, 401)) {
                mappingRequests.set(0)
                mappingStatusSequence = mutableListOf(nonRetryStatus, 201)
                val failed = client.uploadMapping(
                    baseUrl = baseUrl,
                    appKey = secretKey,
                    packageName = "com.example.demo",
                    appVersion = "1.0.0",
                    buildId = "1.0.0-1-abc",
                    mappingFile = mappingFile,
                )
                assertFalse(failed.success)
                assertEquals(nonRetryStatus, failed.statusCode)
                assertEquals(1, failed.attempts)
                assertEquals(1, mappingRequests.get())
                assertFalse("响应消息不得包含 appKey", failed.message.contains(secretKey))
            }

            // 所有日志不得出现明文 appKey。
            assertTrue(logs.none { it.contains(secretKey) })
        } finally {
            server.stop(0)
        }
    }
}
