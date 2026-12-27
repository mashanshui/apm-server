package com.shanshui.performance.gradle

import com.sun.net.httpserver.HttpServer
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

/**
 * 基于真实 AGP 8.13.2、`GradleRunner` 与嵌入式 Mock HTTP Server 的插件端到端功能测试。
 * 覆盖最小配置接入、Debug 默认跳过、Release 自动触发与 buildId 注入一致性、
 * 单独重跑复用同一 buildId、mapping/SO 自动探测与跳过、503 重试、
 * 409/401/403 下 failOnError=false/true 行为及日志脱敏。
 */
class PerformanceSymbolUploadFunctionalTest {

    /** 隔离测试 Android 工程目录。 */
    @get:Rule
    val projectDir = TemporaryFolder()

    /** 测试专用 Mock HTTP Server。 */
    private lateinit var mockServer: HttpServer

    /** 本次测试记录的全部请求。 */
    private val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()

    /** 控制 `/ingest/v1/symbols` 的响应队列（为空时默认返回 201）。 */
    private val mappingResponses = CopyOnWriteArrayList<StubResponse>()

    /** 控制 `/ingest/v1/symbols/native-batches` 的响应队列（为空时默认返回 201）。 */
    private val nativeResponses = CopyOnWriteArrayList<StubResponse>()

    /** mapping 请求计数器。 */
    private val mappingCounter = AtomicInteger(0)

    /** SO 请求计数器。 */
    private val nativeCounter = AtomicInteger(0)

    /** 敏感测试凭据，所有断言均核验其绝不出现在构建日志中。 */
    private val secretAppKey = "ak_test_do_not_log_847291"

    /** 记录的 HTTP 请求摘要。 */
    private data class RecordedRequest(
        /** 请求路径。 */
        val path: String,
        /** 请求头 X-App-Key。 */
        val appKey: String?,
        /** multipart 文本字段表。 */
        val fields: Map<String, String>,
        /** 上传的文件名。 */
        val fileName: String?,
        /** 上传的文件字节数。 */
        val fileSize: Int,
    )

    /** 预设响应模型。 */
    private data class StubResponse(
        /** HTTP 状态码。 */
        val status: Int,
        /** JSON 响应正文。 */
        val body: String,
        /** 可选 Retry-After 秒数。 */
        val retryAfter: String? = null,
    )

    /** 启动 Mock HTTP Server 并校验本机 Android SDK 可用。 */
    @Before
    fun setUp() {
        val sdkDir = System.getProperty("performance.test.androidSdkDir")
            ?: System.getenv("ANDROID_HOME")
            ?: System.getenv("ANDROID_SDK_ROOT")
        assumeTrue("需要本机 Android SDK 以执行真实 AGP GradleRunner 测试", !sdkDir.isNullOrBlank() && File(sdkDir).isDirectory)

        recordedRequests.clear()
        mappingResponses.clear()
        nativeResponses.clear()
        mappingCounter.set(0)
        nativeCounter.set(0)

        mockServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mockServer.createContext("/ingest/v1/symbols") { exchange ->
            val index = mappingCounter.getAndIncrement()
            recordedRequests += parseMultipartRequest(exchange.requestURI.path, exchange.requestHeaders.getFirst("X-App-Key"), exchange.requestHeaders.getFirst("Content-Type"), exchange.requestBody.readBytes())
            val stub = mappingResponses.getOrNull(index)
                ?: StubResponse(201, """{"symbolId":"map-$index","revision":1,"uploadSource":"BUILD_PLUGIN"}""")
            if (stub.retryAfter != null) {
                exchange.responseHeaders.add("Retry-After", stub.retryAfter)
            }
            val bytes = stub.body.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(stub.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        mockServer.createContext("/ingest/v1/symbols/native-batches") { exchange ->
            val index = nativeCounter.getAndIncrement()
            recordedRequests += parseMultipartRequest(exchange.requestURI.path, exchange.requestHeaders.getFirst("X-App-Key"), exchange.requestHeaders.getFirst("Content-Type"), exchange.requestBody.readBytes())
            val stub = nativeResponses.getOrNull(index)
                ?: StubResponse(201, """{"createdCount":1,"replacedCount":0,"unchangedCount":0,"items":[]}""")
            if (stub.retryAfter != null) {
                exchange.responseHeaders.add("Retry-After", stub.retryAfter)
            }
            val bytes = stub.body.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(stub.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        mockServer.start()

        createSampleAndroidProject(sdkDir!!)
    }

    /** 关闭 Mock HTTP Server。 */
    @After
    fun tearDown() {
        if (::mockServer.isInitialized) {
            mockServer.stop(0)
        }
    }

    /** 验证最小配置下 Debug 跳过注入与上传，Release 自动注入一致 buildId、二次构建隔离、单独重跑复用、SO 探测与日志脱敏。 */
    @Test
    fun supportsMinimalSetupDebugSkipReleaseAutoUploadRerunAndSecondBuildIsolation() {
        // 1. Debug 构建默认跳过，不注入随机 buildId，也不触发上传。
        val debugResult = runner("assembleDebug").build()
        assertEquals(TaskOutcome.SUCCESS, debugResult.task(":assembleDebug")?.outcome)
        assertNull(debugResult.task(":injectDebugPerformanceBuildId"))
        assertNull(debugResult.task(":uploadDebugApmSymbols"))
        assertTrue("Debug 构建不应触发网络上传", recordedRequests.isEmpty())
        assertFalse(projectDir.root.resolve("build/outputs/performance-symbol-upload/debug/build-id.txt").exists())

        // 2. 首次 Release 打包自动注入 buildId 并自动触发上传（缺失 SO 优雅跳过）。
        val firstRelease = runner("assembleRelease").build()
        assertEquals(TaskOutcome.SUCCESS, firstRelease.task(":assembleRelease")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, firstRelease.task(":injectReleasePerformanceBuildId")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, firstRelease.task(":uploadReleaseApmSymbols")?.outcome)
        assertFalse("构建日志严禁泄露 appKey", firstRelease.output.contains(secretAppKey))
        assertTrue("缺失原生符号包应记录跳过日志", firstRelease.output.contains("跳过原生符号包上传"))

        val buildIdFile = projectDir.root.resolve("build/outputs/performance-symbol-upload/release/build-id.txt")
        assertTrue(buildIdFile.isFile)
        val firstBuildId = buildIdFile.readText(StandardCharsets.UTF_8).trim()
        assertTrue(firstBuildId.startsWith("1.2.3-7-"))

        // 校验合并后的 Manifest 中写入的 BUILD_ID 与 build-id.txt 及上传请求完全一致。
        val manifestFile = findReleaseMergedManifest()
        assertNotNull("应存在 Release 合并后的 AndroidManifest.xml", manifestFile)
        val manifestXml = manifestFile!!.readText(StandardCharsets.UTF_8)
        assertTrue(manifestXml.contains(BuildIdGenerator.MANIFEST_META_DATA_NAME))
        assertTrue(manifestXml.contains(firstBuildId))

        assertEquals(1, recordedRequests.size)
        val firstReq = recordedRequests[0]
        assertEquals("/ingest/v1/symbols", firstReq.path)
        assertEquals(secretAppKey, firstReq.appKey)
        assertEquals("com.example.plugintest", firstReq.fields["packageName"])
        assertEquals("1.2.3", firstReq.fields["appVersion"])
        assertEquals(firstBuildId, firstReq.fields["buildId"])
        assertTrue(firstReq.fileSize > 0)

        // 资源处理会重新注入中间标识，但未打包时不可覆盖补传记录。
        runner("processReleaseResources").build()
        assertEquals(firstBuildId, buildIdFile.readText())
        recordedRequests.clear()
        val rerunResult = runner("uploadReleaseApmSymbols").build()
        assertEquals(TaskOutcome.SUCCESS, rerunResult.task(":uploadReleaseApmSymbols")?.outcome)
        assertNull("单独重跑上传不得重新执行 Manifest 注入任务", rerunResult.task(":injectReleasePerformanceBuildId"))
        assertEquals(firstBuildId, recordedRequests.single().fields["buildId"])
        assertFalse(rerunResult.output.contains(secretAppKey))

        // 4. 同一版本连续第二次 Release 打包生成新的独立 buildId。
        recordedRequests.clear()
        val secondRelease = runner("assembleRelease").build()
        assertEquals(TaskOutcome.SUCCESS, secondRelease.task(":assembleRelease")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, secondRelease.task(":injectReleasePerformanceBuildId")?.outcome)
        val secondBuildId = buildIdFile.readText(StandardCharsets.UTF_8).trim()
        assertNotEquals("第二次 Release 打包应生成新的 buildId", firstBuildId, secondBuildId)
        val secondMapping = recordedRequests.first { it.path == "/ingest/v1/symbols" }
        assertEquals(secondBuildId, secondMapping.fields["buildId"])

        // 在同一目录关闭混淆，AGP 原有 mapping 不能被关联到新构建。
        val script = projectDir.root.resolve("build.gradle.kts")
        script.writeText(script.readText().replace("isMinifyEnabled = true", "isMinifyEnabled = false"))
        recordedRequests.clear()
        assertTrue(runner("assembleRelease").build().output.contains("跳过 mapping 上传"))
        runner("uploadReleaseApmSymbols").build()
        assertTrue(recordedRequests.isEmpty())
    }

    /** 编译带 GNU Build ID、调试信息及符号表的 arm64 测试库。 */
    private fun compileNativeFixture() {
        // 使用 GradleRunner 工程对应的本机 SDK。
        val sdk = File(System.getProperty("performance.test.androidSdkDir"))
        // 选取本机已安装的 NDK 编译器。
        val clang = sdk.resolve("ndk").walkTopDown().maxDepth(7)
            .firstOrNull { it.name in setOf("clang", "clang.exe") && it.isFile }
        assumeTrue("需要本机 NDK", clang != null)
        // 样例函数仅用于触发 AGP 的原生调试符号提取。
        val source = projectDir.newFile("sample.c")
        source.writeText("/** 返回样例值。 */ int sample(void) { return 42; }")
        // 主源集中的库供所有渠道复用。
        val library = projectDir.root.resolve("src/main/jniLibs/arm64-v8a/libsample.so")
        library.parentFile.mkdirs()
        // 生成服务端可识别的 ELF。
        val compile = ProcessBuilder(clang!!.absolutePath, "--target=aarch64-linux-android23", "-g",
            "-shared", "-Wl,--build-id=sha1", source.absolutePath, "-o", library.absolutePath).inheritIO().start()
        assertEquals(0, compile.waitFor())
    }

    /** 比较实际供上传和补传使用的 ZIP 条目，区分完整调试信息与符号表。 */
    private fun assertNativeArchive(variant: String, suffix: String?) {
        // 检查插件确认的最终产物，不能只看 AGP 的默认输出目录。
        val archive = projectDir.root.resolve("build/outputs/performance-symbol-upload/$variant/native-debug-symbols.zip")
        if (suffix == null) {
            assertFalse("$variant 不得保留原生上传包", archive.exists())
            return
        }
        ZipFile(archive).use { zip ->
            assertEquals(listOf("arm64-v8a/libsample.so.$suffix"),
                zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList())
        }
    }

    /** 验证显式 NONE、SYMBOL_TABLE 和未配置渠道同次构建互不影响，补传不读取历史包。 */
    @Test
    fun respectsFlavorLevelsAndIsolatesDefaultFull() {
        compileNativeFixture()
        // 显式禁用渠道预置上次构建的旧包，验证打包和补传均不会取用。
        val stale = projectDir.root.resolve("build/outputs/performance-symbol-upload/freeRelease/native-debug-symbols.zip")
        stale.parentFile.mkdirs()
        stale.writeText("stale")
        projectDir.root.resolve("build.gradle.kts").appendText("""
            android {
                flavorDimensions += "tier"
                productFlavors {
                    create("free") { dimension = "tier"; ndk.debugSymbolLevel = "NONE" }
                    create("mini") { dimension = "tier"; ndk.debugSymbolLevel = "SYMBOL_TABLE" }
                    create("paid") { dimension = "tier" }
                }
            }
        """.trimIndent())
        runner("assembleFreeRelease", "assembleMiniRelease", "bundlePaidRelease").build()
        assertNativeArchive("freeRelease", null)
        assertNativeArchive("miniRelease", "sym")
        assertNativeArchive("paidRelease", "dbg")
        assertEquals(2, recordedRequests.count { it.path.endsWith("/native-batches") })
        recordedRequests.clear()
        runner("uploadFreeReleaseApmSymbols").build()
        assertEquals("/ingest/v1/symbols", recordedRequests.single().path)
        recordedRequests.clear()
        runner("uploadPaidReleaseApmSymbols").build()
        assertEquals(1, recordedRequests.count { it.path.endsWith("/native-batches") })
    }

    /** 验证不同渠道维度、默认配置与构建类型冲突时仍由 AGP 决定符号级别。 */
    @Test
    fun respectsNativeLevelPrecedenceAcrossDimensions() {
        compileNativeFixture()
        // 第一个维度优先于第二个维度，构建类型又优先于所有渠道。
        val script = projectDir.root.resolve("build.gradle.kts")
        script.appendText("""
            android {
                defaultConfig.ndk.debugSymbolLevel = "FULL"
                flavorDimensions += listOf("tier", "region")
                productFlavors {
                    create("mini") { dimension = "tier"; ndk.debugSymbolLevel = "SYMBOL_TABLE" }
                    create("east") { dimension = "region"; ndk.debugSymbolLevel = "NONE" }
                }
            }
        """.trimIndent())
        runner("assembleMiniEastRelease").build()
        assertNativeArchive("miniEastRelease", "sym")
        recordedRequests.clear()
        script.appendText("\nandroid.buildTypes.getByName(\"release\").ndk.debugSymbolLevel = \"NONE\"\n")
        runner("uploadMiniEastReleaseApmSymbols").build()
        runner("assembleMiniEastRelease").build()
        assertNativeArchive("miniEastRelease", null)
        assertTrue(recordedRequests.none { it.path.endsWith("/native-batches") })
    }

    /** 只开启 paidDebug 时，未配置级别的 freeDebug 也不能被连带启用。 */
    @Test
    fun limitsFullExtractionToExplicitDebugVariant() {
        compileNativeFixture()
        projectDir.root.resolve("build.gradle.kts").appendText("""
            android {
                flavorDimensions += "tier"
                productFlavors {
                    create("free") { dimension = "tier" }
                    create("paid") { dimension = "tier" }
                }
            }
            performanceSymbolUpload.enabledVariants.add("paidDebug")
        """.trimIndent())
        // 同一任务图同时构建两个渠道，检查提取、注入与上传三个环节。
        val result = runner("assembleFreeDebug", "assemblePaidDebug").build()
        assertNull(result.task(":extractFreeDebugNativeDebugMetadata"))
        assertNull(result.task(":injectFreeDebugPerformanceBuildId"))
        assertNull(result.task(":uploadFreeDebugApmSymbols"))
        assertNativeArchive("freeDebug", null)
        assertNativeArchive("paidDebug", "dbg")
        assertEquals("/ingest/v1/symbols/native-batches", recordedRequests.single().path)
    }

    /** 用 NDK 生成真实带调试信息的 SO，检查 AAB 自动上传与 APK 中数字标识的最终编码。 */
    @Test
    fun uploadsBundleNativeSymbolsAndPreservesNumericBuildId() {
        compileNativeFixture()
        // 使用本机 AAPT2 检查最终二进制清单。
        val sdk = File(System.getProperty("performance.test.androidSdkDir"))
        val aapt = sdk.resolve("build-tools").walkTopDown().maxDepth(2)
            .filter { it.name == "aapt2" || it.name == "aapt2.exe" }.maxByOrNull { it.absolutePath }
        assumeTrue("需要本机 AAPT2", aapt != null)
        projectDir.root.resolve("build.gradle.kts").appendText(
            "\nandroid.buildTypes.getByName(\"release\").ndk.debugSymbolLevel = \"FULL\"\n" +
                "performanceSymbolUpload.buildId.set(\"00123\")\n",
        )
        runner("bundleRelease").build()
        assertEquals("00123", recordedRequests.first().fields["buildId"])
        val native = recordedRequests.last()
        assertEquals("/ingest/v1/symbols/native-batches", native.path)
        assertEquals("com.example.plugintest", native.fields["packageName"])
        assertEquals("1.2.3", native.fields["appVersion"])
        assertNull(native.fields["buildId"])
        assertTrue(native.fileSize > 0)
        recordedRequests.clear()
        runner("uploadReleaseApmSymbols").build()
        assertEquals(2, recordedRequests.size)
        assertEquals(native.fileSize, recordedRequests.last().fileSize)
        runner("assembleRelease").build()
        // 校验二进制 Manifest 的值和类型，文本 XML 无法发现整数转换。
        val apk = projectDir.root.resolve("build/outputs/apk/release").listFiles()!!.single { it.extension == "apk" }
        val dump = ProcessBuilder(aapt!!.absolutePath, "dump", "xmltree", "--file", "AndroidManifest.xml",
            apk.absolutePath).redirectErrorStream(true).start()
        val manifest = dump.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, dump.waitFor())
        assertTrue(manifest.substringAfter(BuildIdGenerator.MANIFEST_META_DATA_NAME).contains("=\"00123\""))
    }

    /** 验证未显式配置 debugSymbolLevel 时默认启用 FULL，宿主显式配置或关闭 uploadNativeSymbols 时以宿主配置为准。 */
    @Test
    fun defaultsNativeDebugSymbolLevelToFullAndRespectsExplicitOverride() {
        val buildScript = projectDir.root.resolve("build.gradle.kts")
        val baseScript = buildScript.readText(StandardCharsets.UTF_8)
        val probeTask = """
            tasks.register("printDebugSymbolLevels") {
                doLast {
                    val releaseLevel = android.buildTypes.getByName("release").ndk.debugSymbolLevel?.uppercase() ?: "UNSET"
                    val debugLevel = android.buildTypes.getByName("debug").ndk.debugSymbolLevel?.uppercase() ?: "UNSET"
                    println("LEVEL_PROBE release=${'$'}releaseLevel debug=${'$'}debugLevel")
                }
            }
        """.trimIndent()

        // 1. 宿主未配置 debugSymbolLevel：release 默认变为 FULL，debug 仍保持未设置；含原生 SO 时可直接自动上传。
        buildScript.writeText("$baseScript\n$probeTask\n", StandardCharsets.UTF_8)
        val defaultProbe = runner("printDebugSymbolLevels").build()
        assertTrue(defaultProbe.output.contains("LEVEL_PROBE release=FULL debug=UNSET"))

        val sdk = File(System.getProperty("performance.test.androidSdkDir"))
        val clang = sdk.resolve("ndk").walkTopDown().maxDepth(7)
            .firstOrNull { it.name in setOf("clang", "clang.exe") && it.isFile }
        if (clang != null) {
            val source = projectDir.newFile("default_full_sample.c")
            source.writeText("int default_full_sample(void) { return 7; }")
            val library = projectDir.root.resolve("src/main/jniLibs/arm64-v8a/libdefaultfull.so")
            library.parentFile.mkdirs()
            val compile = ProcessBuilder(
                clang.absolutePath, "--target=aarch64-linux-android23", "-g",
                "-shared", "-Wl,--build-id=sha1", source.absolutePath, "-o", library.absolutePath,
            ).inheritIO().start()
            assertEquals(0, compile.waitFor())

            recordedRequests.clear()
            val autoNativeBuild = runner("assembleRelease").build()
            assertEquals(TaskOutcome.SUCCESS, autoNativeBuild.task(":assembleRelease")?.outcome)
            assertTrue(
                "未手动配 debugSymbolLevel 时应默认 FULL 并自动上传 SO 符号包",
                recordedRequests.any { it.path == "/ingest/v1/symbols/native-batches" && it.fileSize > 0 },
            )
        }

        // 2. 宿主显式配置 SYMBOL_TABLE 时以宿主为准。
        buildScript.writeText(
            "$baseScript\nandroid.buildTypes.getByName(\"release\").ndk.debugSymbolLevel = \"SYMBOL_TABLE\"\n$probeTask\n",
            StandardCharsets.UTF_8,
        )
        val symbolTableProbe = runner("printDebugSymbolLevels").build()
        assertTrue(symbolTableProbe.output.contains("LEVEL_PROBE release=SYMBOL_TABLE debug=UNSET"))

        // 3. 宿主显式配置 NONE 时以宿主为准，且不上传 SO 符号包。
        buildScript.writeText(
            "$baseScript\nandroid.buildTypes.getByName(\"release\").ndk.debugSymbolLevel = \"NONE\"\n$probeTask\n",
            StandardCharsets.UTF_8,
        )
        val noneProbe = runner("printDebugSymbolLevels").build()
        assertTrue(noneProbe.output.contains("LEVEL_PROBE release=NONE debug=UNSET"))
        recordedRequests.clear()
        runner("assembleRelease").build()
        assertTrue(
            "显式 NONE 时不应上传 SO 符号包",
            recordedRequests.none { it.path == "/ingest/v1/symbols/native-batches" },
        )

        // 4. 宿主关闭 uploadNativeSymbols 时不修改 debugSymbolLevel。
        buildScript.writeText(
            "$baseScript\nperformanceSymbolUpload.uploadNativeSymbols.set(false)\n$probeTask\n",
            StandardCharsets.UTF_8,
        )
        val disabledProbe = runner("printDebugSymbolLevels").build()
        assertTrue(disabledProbe.output.contains("LEVEL_PROBE release=UNSET debug=UNSET"))
    }

    /** 验证 autoUpload=false 离线跳过、503 重试、以及 409/401/403 下 failOnError=false 与 true 的降级和阻断行为。 */
    @Test
    fun supportsAutoUploadOffRetry503AndFailOnErrorModes() {
        // 1. 通过 Gradle 属性关闭自动上传：打包正常完成且跳过上传。
        val offlineBuild = runner("assembleRelease", "-Pperformance.symbolUpload.autoUpload=false").build()
        assertEquals(TaskOutcome.SUCCESS, offlineBuild.task(":assembleRelease")?.outcome)
        assertNull(offlineBuild.task(":uploadReleaseApmSymbols"))
        assertTrue(recordedRequests.isEmpty())

        // 用包含换行的假凭据验证请求构造异常不会泄露任何一段密钥。
        val malformed = "-Pperformance.symbolUpload.appKey=firstSecretPart\nsecondSecretPart"
        val warning = runner("uploadReleaseApmSymbols", malformed).build()
        val failure = runner("uploadReleaseApmSymbols", malformed, "-Pperformance.symbolUpload.failOnError=true").buildAndFail()
        for (result in listOf(warning, failure)) {
            assertTrue(result.output.contains("非法字符"))
            assertFalse(result.output.contains("firstSecretPart"))
            assertFalse(result.output.contains("secondSecretPart"))
        }
        assertTrue(recordedRequests.isEmpty())

        // 2. 503 带 Retry-After: 1 后重试成功。
        mappingCounter.set(0)
        mappingResponses.clear()
        mappingResponses.addAll(
            listOf(
                StubResponse(503, """{"code":"SYMBOL_STORE_UNAVAILABLE","message":"busy"}""", retryAfter = "1"),
                StubResponse(201, """{"symbolId":"retry-ok","revision":1,"uploadSource":"BUILD_PLUGIN"}"""),
            ),
        )
        val retryResult = runner("uploadReleaseApmSymbols").build()
        assertEquals(TaskOutcome.SUCCESS, retryResult.task(":uploadReleaseApmSymbols")?.outcome)
        assertEquals(2, recordedRequests.size)
        assertFalse(retryResult.output.contains(secretAppKey))

        // 3. 409 / 401 / 403 下：默认 failOnError=false 告警不阻断且只请求 1 次；failOnError=true 阻断构建且不泄露 appKey。
        for (errorCase in listOf(
            Triple(409, "SYMBOL_CONFLICT", "摘要冲突 $secretAppKey"),
            Triple(401, "INVALID_APP_KEY", "无效凭据 $secretAppKey"),
            Triple(403, "PACKAGE_NAME_MISMATCH", "包名不匹配 $secretAppKey"),
        )) {
            val (status, code, msg) = errorCase
            // failOnError = false（默认）
            recordedRequests.clear()
            mappingCounter.set(0)
            mappingResponses.clear()
            mappingResponses.add(StubResponse(status, """{"code":"$code","message":"$msg"}"""))
            val warnResult = runner("uploadReleaseApmSymbols").build()
            assertEquals(TaskOutcome.SUCCESS, warnResult.task(":uploadReleaseApmSymbols")?.outcome)
            assertEquals("不可重试错误 $status 不应重试", 1, recordedRequests.size)
            assertTrue(warnResult.output.contains(code))
            assertTrue(warnResult.output.contains("uploadReleaseApmSymbols"))
            assertFalse("默认告警日志严禁泄露 appKey", warnResult.output.contains(secretAppKey))

            // failOnError = true（CI 严格模式）
            recordedRequests.clear()
            mappingCounter.set(0)
            mappingResponses.clear()
            mappingResponses.add(StubResponse(status, """{"code":"$code","message":"$msg"}"""))
            val failResult = runner("uploadReleaseApmSymbols", "-Pperformance.symbolUpload.failOnError=true").buildAndFail()
            assertEquals(TaskOutcome.FAILED, failResult.task(":uploadReleaseApmSymbols")?.outcome)
            assertEquals("严格模式不可重试错误 $status 不应重试", 1, recordedRequests.size)
            assertTrue(failResult.output.contains(code))
            assertFalse("严格失败日志严禁泄露 appKey", failResult.output.contains(secretAppKey))
        }
    }

    /** 构造指向当前隔离测试工程的 GradleRunner（通过 settings.gradle.kts includeBuild 加载插件，与真实宿主一致）。 */
    private fun runner(vararg args: String): GradleRunner {
        return GradleRunner.create()
            .withProjectDir(projectDir.root)
            .withArguments(*args, "--stacktrace")
            .forwardOutput()
    }

    /** 查找 AGP 输出的 Release 合并后 AndroidManifest.xml。 */
    private fun findReleaseMergedManifest(): File? {
        val intermediates = projectDir.root.resolve("build/intermediates")
        if (!intermediates.isDirectory) return null
        return intermediates.walkTopDown()
            .firstOrNull { file ->
                file.isFile &&
                    file.name == "AndroidManifest.xml" &&
                    file.path.contains("release", ignoreCase = true) &&
                    file.readText(StandardCharsets.UTF_8).contains(BuildIdGenerator.MANIFEST_META_DATA_NAME)
            }
    }

    /** 在临时目录创建最小真实 Android Application 工程。 */
    private fun createSampleAndroidProject(sdkDir: String) {
        val escapedSdk = sdkDir.replace("\\", "\\\\").replace(":", "\\:")
        projectDir.newFile("local.properties").writeText("sdk.dir=$escapedSdk\n", StandardCharsets.UTF_8)
        projectDir.newFile("gradle.properties").writeText(
            """
            android.useAndroidX=false
            org.gradle.jvmargs=-Xmx1536m
            """.trimIndent() + "\n",
            StandardCharsets.UTF_8,
        )
        val pluginProjectDir = File(
            System.getProperty("performance.test.pluginProjectDir")
                ?: error("缺少 performance.test.pluginProjectDir 系统属性"),
        ).absolutePath.replace("\\", "\\\\")
        projectDir.newFile("settings.gradle.kts").writeText(
            """
            pluginManagement {
                includeBuild("$pluginProjectDir")
                repositories {
                    mavenLocal()
                    maven { url = uri("https://maven.aliyun.com/repository/google") }
                    maven { url = uri("https://maven.aliyun.com/repository/central") }
                    maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    mavenLocal()
                    maven { url = uri("https://maven.aliyun.com/repository/google") }
                    maven { url = uri("https://maven.aliyun.com/repository/central") }
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = "plugin-functional-test-app"
            """.trimIndent() + "\n",
            StandardCharsets.UTF_8,
        )
        val baseUrl = "http://127.0.0.1:${mockServer.address.port}"
        projectDir.newFile("build.gradle.kts").writeText(
            """
            plugins {
                id("com.android.application") version "8.13.2"
                id("com.shanshui.performance.symbol-upload")
            }

            android {
                namespace = "com.example.plugintest"
                compileSdk = 36

                defaultConfig {
                    applicationId = "com.example.plugintest"
                    minSdk = 23
                    targetSdk = 36
                    versionCode = 7
                    versionName = "1.2.3"
                }

                buildTypes {
                    release {
                        isMinifyEnabled = true
                        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
                    }
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_11
                    targetCompatibility = JavaVersion.VERSION_11
                }
            }

            performanceSymbolUpload {
                appKey.set("$secretAppKey")
                baseUrl.set("$baseUrl")
            }
            """.trimIndent() + "\n",
            StandardCharsets.UTF_8,
        )

        val manifestDir = File(projectDir.root, "src/main").apply { mkdirs() }
        File(manifestDir, "AndroidManifest.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:label="PluginTest">
                    <activity android:name=".MainActivity" android:exported="true" />
                </application>
            </manifest>
            """.trimIndent() + "\n",
            StandardCharsets.UTF_8,
        )

        val javaDir = File(projectDir.root, "src/main/java/com/example/plugintest").apply { mkdirs() }
        File(javaDir, "MainActivity.java").writeText(
            """
            package com.example.plugintest;

            import android.app.Activity;
            import android.os.Bundle;

            public class MainActivity extends Activity {
                @Override
                protected void onCreate(Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    helperMethod("hello");
                }

                private String helperMethod(String value) {
                    return value + "-ok";
                }
            }
            """.trimIndent() + "\n",
            StandardCharsets.UTF_8,
        )
    }

    /** 简单解析测试 Mock Server 收到的 multipart/form-data 字段和文件信息。 */
    private fun parseMultipartRequest(
        path: String,
        appKey: String?,
        contentType: String?,
        bodyBytes: ByteArray,
    ): RecordedRequest {
        val boundary = contentType?.substringAfter("boundary=", "")?.trim().orEmpty()
        val bodyText = bodyBytes.toString(StandardCharsets.ISO_8859_1)
        val parts = if (boundary.isNotEmpty()) bodyText.split("--$boundary") else emptyList()
        val fields = linkedMapOf<String, String>()
        var fileName: String? = null
        var fileSize = 0
        for (part in parts) {
            if (!part.contains("Content-Disposition:")) continue
            val headerEnd = part.indexOf("\r\n\r\n")
            if (headerEnd < 0) continue
            val headers = part.substring(0, headerEnd)
            val content = part.substring(headerEnd + 4).removeSuffix("\r\n")
            val name = Regex("""name="([^"]+)"""").find(headers)?.groupValues?.get(1) ?: continue
            val fileMatch = Regex("""filename="([^"]+)"""").find(headers)
            if (fileMatch != null) {
                fileName = fileMatch.groupValues[1]
                fileSize = content.toByteArray(StandardCharsets.ISO_8859_1).size
            } else {
                fields[name] = String(content.toByteArray(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
            }
        }
        return RecordedRequest(
            path = path,
            appKey = appKey,
            fields = fields,
            fileName = fileName,
            fileSize = fileSize,
        )
    }
}
