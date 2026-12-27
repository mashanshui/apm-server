import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "1.9.25"
    `java-gradle-plugin`
    `maven-publish`
}

/** 统一沿用 Performance SDK 发布坐标，支持通过 Gradle 属性覆盖版本。 */
val performanceGroupId = providers.gradleProperty("performance.groupId")
    .orElse("com.shanshui.nativelib")
    .get()
val performanceVersion = providers.gradleProperty("performance.version")
    .orElse("1.0.0")
    .get()

group = performanceGroupId
version = performanceVersion

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    withSourcesJar()
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

dependencies {
    // 仅在编译期依赖 AGP 公开 Variant API，运行期由宿主工程的 AGP 提供，避免类路径冲突。
    compileOnly("com.android.tools.build:gradle-api:8.13.2")

    testImplementation(gradleTestKit())
    testImplementation("junit:junit:4.13.2")
}

gradlePlugin {
    plugins {
        create("symbolUpload") {
            id = "com.shanshui.performance.symbol-upload"
            implementationClass = "com.shanshui.performance.gradle.PerformanceSymbolUploadPlugin"
            displayName = "Performance APM Symbol Auto Upload Plugin"
            description = "在 Android 构建期自动注入 buildId 并在打包完成后上传 R8 mapping 与原生 SO 调试符号包。"
        }
    }
}

publishing {
    repositories {
        mavenLocal()
    }
}

tasks.withType<Test>().configureEach {
    useJUnit()
    // 传递当前插件工程根目录，供 GradleRunner 通过真实 includeBuild 与 AGP 同类加载器联调。
    systemProperty("performance.test.pluginProjectDir", projectDir.absolutePath)
    // 向 GradleRunner 功能测试传递本机 Android SDK 路径（若存在）以便运行真实 AGP 构建测试。
    val androidHome = System.getenv("ANDROID_HOME")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: run {
            val localProps = projectDir.parentFile.resolve("local.properties")
            if (localProps.isFile) {
                localProps.readLines()
                    .firstOrNull { it.startsWith("sdk.dir=") }
                    ?.substringAfter("sdk.dir=")
                    ?.replace("\\:", ":")
                    ?.replace("\\\\", "\\")
            } else {
                null
            }
        }
    if (!androidHome.isNullOrBlank()) {
        systemProperty("performance.test.androidSdkDir", androidHome)
    }
}
