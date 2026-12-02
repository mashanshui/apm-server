plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.shanshui.modularconsumer.leak"
    // 针对真实发布坐标构建的混淆目标 APK 运行仪器测试。
    testBuildType = "release"
    defaultConfig { testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
}

/** 本次消费验证的 SDK 发布版本。 */
val performanceVersion = providers.gradleProperty("performance.version").getOrElse("1.0.0")

dependencies {
    // 只声明独立 Leak 坐标，验证基础设施和 KOOM 的传递依赖。
    implementation("com.shanshui.nativelib:performance-leak:$performanceVersion")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation(kotlin("stdlib"))
}
