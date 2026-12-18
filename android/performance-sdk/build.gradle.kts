plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}

android {
    namespace = "com.shanshui.performance.sdk"
    // 库模块的 instrumentation APK 在 Android 15 上验证。
    defaultConfig { targetSdk = 35 }

    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    api(project(":performance-core"))
    api(project(":performance-transport"))
    api(project(":performance-crash"))
    api(project(":performance-anr"))
    api(project(":performance-jank"))
    api(project(":performance-metrics"))
    api(project(":performance-leak"))
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.espresso.core)
}

// 仅测试 APK 复用示例工程的重复 JNI 依赖选择，不改变发布 AAR。
androidComponents.onVariants { variant ->
    variant.androidTest?.packaging?.jniLibs?.pickFirsts?.addAll(
        listOf("lib/*/libc++_shared.so", "lib/*/libshadowhook.so", "lib/*/libshadowhook_nothing.so")
    )
}
