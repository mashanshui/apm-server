import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import groovy.json.JsonOutput
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    id("com.shanshui.performance.symbol-upload")
}

/** 未跟踪的签名配置；Gradle 属性可显式覆盖同名字段。 */
val localSigningProperties = providers.fileContents(
    rootProject.layout.projectDirectory.file(".signing/signing.properties"),
).asText.orElse("").map { content -> Properties().apply { load(content.reader()) } }

/**
 * 读取本地签名参数，不在配置或任务日志中输出值。
 * @param name 完整 Gradle 属性名。
 * @return 非空参数，缺少时返回 null。
 */
fun signingValue(name: String): String? = providers.gradleProperty(name)
    .orElse(localSigningProperties.map { it.getProperty(name, "") })
    .get().takeIf { it.isNotBlank() }

/** App 与独立消费者共用的四个签名参数。 */
val signingValues = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .associateWith { signingValue("performance.signing.$it") }
/** 只有完整且使用绝对证书路径的配置才允许显式签名。 */
val signingReady = signingValues.values.all { it != null } && File(signingValues["storeFile"].orEmpty()).isAbsolute

/** AGP 在配置缺失时可能不注册签名任务，因此始终提供独立门禁。 */
val validateLocalReleaseSigning = tasks.register("validateLocalReleaseSigning") {
    group = "verification"
    description = "核验本机 Release 签名配置，不输出参数值。"
    doLast {
        check(signingReady) { "Release 签名需要完整 performance.signing.* 本地配置和绝对 storeFile 路径" }
        logger.lifecycle("已核验示例 App 的本地签名配置")
    }
}
// 缺少 Release 配置不影响 Debug；任何 Release 打包必须通过独立门禁。
tasks.matching {
    it.name in setOf("validateSigningRelease", "packageRelease", "packageReleaseAndroidTest", "bundleRelease")
}.configureEach { dependsOn(validateLocalReleaseSigning) }

/** APK 打包后导出同次构建的标识，优先读取插件生成的 build-id.txt，未启用变体回退版本默认标识。 */
abstract class ExportPerformanceBuildInfo : DefaultTask() {
    /** 插件在启用变体写入的 build-id.txt（Debug 变体默认跳过注入时不存在）。 */
    @get:Internal
    abstract val buildIdFile: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirectory: DirectoryProperty

    @get:Internal
    abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    init {
        // 每次打包重新核对插件产出的 build-id.txt，确保 build-info.json 与 APK 内 Manifest 一致。
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun export() {
        val artifacts = checkNotNull(builtArtifactsLoader.get().load(apkDirectory.get())) {
            "未找到 APK 产物元数据，无法导出 buildId"
        }
        val firstElement = artifacts.elements.firstOrNull()
        val fallbackBuildId = "${firstElement?.versionName ?: "unknown"}-${firstElement?.versionCode ?: 0}"
        val resolvedBuildId = buildIdFile.orNull?.asFile
            ?.takeIf { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: fallbackBuildId
        // 版本信息从实际产物读取，兼容一个变体输出多个 APK。
        val metadata = linkedMapOf(
            "buildId" to resolvedBuildId,
            "applicationId" to artifacts.applicationId,
            "variantName" to artifacts.variantName,
            "outputs" to artifacts.elements.map { artifact ->
                linkedMapOf(
                    "outputFile" to File(artifact.outputFile).name,
                    "versionCode" to artifact.versionCode,
                    "versionName" to artifact.versionName,
                )
            },
        )
        val destination = outputFile.get().asFile
        destination.parentFile.mkdirs()
        destination.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(metadata)) + "\n", Charsets.UTF_8)
    }
}

fun buildConfigString(value: String): String {
    return "\"${value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")}\""
}

/** 示例应用的 versionCode。 */
val performanceVersionCode = providers.gradleProperty("performance.versionCode").map(String::toInt).getOrElse(1)

/** 示例应用的 versionName。 */
val performanceVersionName = providers.gradleProperty("performance.versionName").getOrElse("1.0")

/** 示例应用的本机配置，不纳入版本控制。 */
val localPerformanceProperties = providers.fileContents(
    rootProject.layout.projectDirectory.file(".performance.local.properties"),
).asText.orElse("").map { content -> Properties().apply { load(content.reader()) } }

/** Gradle 属性优先，其次读取本机配置；不硬编码真实上报凭据。 */
val performanceAppKey = providers.gradleProperty("performance.appKey")
    .orElse(localPerformanceProperties.map { it.getProperty("performance.appKey", "local-demo-app-key") })
    .get()

if (performanceAppKey == "local-demo-app-key") {
    logger.warn("示例应用未配置有效 App Key，上报到服务端将无法通过认证。")
}

/** 联调入口仅供本机测试，空值继续使用 SDK 默认地址。 */
val performanceBaseUrl = providers.gradleProperty("performance.baseUrl").getOrElse("")
/** 显式 Debug 联调时关闭无关组件，并允许测试专用启动故障探针。 */
val performanceMemoryJointTest = providers.gradleProperty("performance.memoryJointTest").map(String::toBoolean).getOrElse(false)
/** 显式联调构建使用独立应用 ID，并关闭其他监控能力。 */
val performanceAnrAcceptance = providers.gradleProperty("performance.anrAcceptance").map(String::toBoolean).getOrElse(false)
/** 显式启用 Leak 隔离验收，短间隔只用于 Debug 测试接线。 */
val performanceLeakAcceptance = providers.gradleProperty("performance.leakAcceptance").map(String::toBoolean).getOrElse(false)

check(!(performanceAnrAcceptance && performanceLeakAcceptance)) {
    "ANR 和 Leak 隔离验收不能同时启用"
}

android {
    namespace = "com.shanshui.performance"
    // 默认测试混淆后的 Release；可用 -Pperformance.testBuildType=debug 保留本机 Debug 应用数据。
    testBuildType = providers.gradleProperty("performance.testBuildType").orElse("release").get()
    compileSdk {
        version = release(36)
    }

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.shanshui.performance"
        minSdk = 23
        targetSdk = 36
        versionCode = performanceVersionCode
        versionName = performanceVersionName

        // 独立 ANR 组合测试需要自行控制 Application 和 SDK 初始化顺序。
        testInstrumentationRunner = if (providers.gradleProperty("performance.anrIsolatedTestRunner").orNull == "true") {
            "com.shanshui.performance.AnrIsolatedTestRunner"
        } else {
            "androidx.test.runner.AndroidJUnitRunner"
        }
        buildConfigField("String", "PERFORMANCE_APP_KEY", buildConfigString(performanceAppKey))
        buildConfigField("String", "PERFORMANCE_BASE_URL", buildConfigString(performanceBaseUrl))
        buildConfigField("boolean", "PERFORMANCE_MEMORY_JOINT_TEST", performanceMemoryJointTest.toString())
        buildConfigField("boolean", "PERFORMANCE_ANR_ACCEPTANCE", performanceAnrAcceptance.toString())
        buildConfigField("boolean", "PERFORMANCE_LEAK_ACCEPTANCE", performanceLeakAcceptance.toString())
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        // Release 使用本地原证书，缺少配置时不回退为另一张证书。
        create("release") {
            storeFile = signingValues["storeFile"]?.let(::File)
            storePassword = signingValues["storePassword"]
            keyAlias = signingValues["keyAlias"]
            keyPassword = signingValues["keyPassword"]
        }
    }

    buildTypes {
        debug {
            // 联调包使用独立应用 ID，避免覆盖设备中已有的示例应用。
            if (performanceAnrAcceptance) applicationIdSuffix = ".anraccept"
            if (performanceLeakAcceptance) applicationIdSuffix = ".leaktest"
        }
        release {
            if (performanceAnrAcceptance) {
                // 联调 Release 使用独立包名与可混淆的受控阻塞探针。
                applicationIdSuffix = ".anrrelease"
                proguardFile("proguard-anr-acceptance.pro")
            }
            // 保持既有 Release 证书身份，由未跟踪配置指定。
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packagingOptions {
        // Native Crash 回溯程序必须从 APK 安装目录解压后执行。
        jniLibs.useLegacyPackaging = true
        // Rhea 初始化依赖 ShadowHook；多依赖重复时只保留一个实现，不能排除。
        pickFirst("lib/*/libshadowhook.so")
        pickFirst("lib/*/libshadowhook_nothing.so")
        // apk打包时选择第一个libc++_shared.so，运行时可能遇到不可预知的bug，慎用！
        pickFirst ("lib/*/libc++_shared.so")
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

performanceSymbolUpload {
    appKey.set(performanceAppKey)
    // Gradle 在宿主机运行，默认直连本机 Nginx，模拟器仍使用 SDK 默认地址。
    baseUrl.set(performanceBaseUrl.ifBlank { "http://127.0.0.1:8080" })
}

androidComponents {
    onVariants(selector().all()) { variant ->
        val variantTaskName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val exportBuildInfo = tasks.register<ExportPerformanceBuildInfo>("export${variantTaskName}BuildInfo") {
            // APK 监听任务早于 assemble 完成，读取对应注入任务的产物，禁用插件时忽略历史文件。
            if ("inject${variantTaskName}PerformanceBuildId" in tasks.names) {
                buildIdFile.set(tasks.named<com.shanshui.performance.gradle.InjectPerformanceBuildIdTask>(
                    "inject${variantTaskName}PerformanceBuildId",
                ).flatMap { it.buildIdOutputFile })
            }
            builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
            // 独立输出目录避免改写 AGP 元数据，或让生成文件成为 APK 目录的输入。
            outputFile.set(layout.buildDirectory.file("outputs/build-info/${variant.name}/build-info.json"))
        }
        // 监听最终 APK 产物，assemble 和 Android Studio 的 APK 打包均会触发导出。
        variant.artifacts.use(exportBuildInfo)
            .wiredWith(ExportPerformanceBuildInfo::apkDirectory)
            .toListenTo(SingleArtifact.APK)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    // 全量监控入口与原生工具按显式能力分别接入。
    implementation(project(":performance-sdk"))
    implementation(project(":performance-native-tools"))
    implementation(libs.androidx.lifecycle.common.jvm)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    // 在设备测试中捕获本机请求，核验 ANR 不进入现有上传链路。
    androidTestImplementation(libs.okhttp.mockwebserver)
    // 设备测试直接检查 ByteHook 与既有 Rhea 的共存状态。
    androidTestImplementation(libs.bytehook)
    // Release 仪器测试直接调用 Kotlin 标准库扩展，确保测试 APK 携带其运行时实现。
    androidTestImplementation(kotlin("stdlib"))
    // 4.3.2 使用 Kotlin 2.2 元数据；示例依赖同步到可被 Kotlin 1.9 编译的版本。
    implementation("io.github.cymchad:BaseRecyclerViewAdapterHelper4:4.1.4")
}
