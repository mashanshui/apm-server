package com.shanshui.performance.gradle

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.VariantOutputConfiguration
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.bundling.Zip
import java.io.File
import java.nio.file.Files
import java.util.Properties

/**
 * Android 应用构建期符号表自动上传 Gradle 插件（ID：`com.shanshui.performance.symbol-upload`）。
 * 负责为启用变体（默认 `!debuggable`）注入唯一 `buildId` 至 `MERGED_MANIFEST`，
 * 注册 `upload<Variant>ApmSymbols` 任务并默认挂载在 `assemble<Variant>` 与 `bundle<Variant>` 之后执行。
 */
class PerformanceSymbolUploadPlugin : Plugin<Project> {

    /** 向宿主 Android Application 工程注册扩展与变体任务。 */
    override fun apply(project: Project) {
        val extension = project.extensions.create(
            PerformanceSymbolUploadExtension.EXTENSION_NAME,
            PerformanceSymbolUploadExtension::class.java,
        )

        val propertyEnabled = SymbolUploadConfigValidator.parseOptionalBooleanProperty(
            PerformanceSymbolUploadExtension.PROP_ENABLED,
            project.providers.gradleProperty(PerformanceSymbolUploadExtension.PROP_ENABLED).orNull,
        )
        val propertyAutoUpload = SymbolUploadConfigValidator.parseOptionalBooleanProperty(
            PerformanceSymbolUploadExtension.PROP_AUTO_UPLOAD,
            project.providers.gradleProperty(PerformanceSymbolUploadExtension.PROP_AUTO_UPLOAD).orNull,
        )
        val propertyFailOnError = SymbolUploadConfigValidator.parseOptionalBooleanProperty(
            PerformanceSymbolUploadExtension.PROP_FAIL_ON_ERROR,
            project.providers.gradleProperty(PerformanceSymbolUploadExtension.PROP_FAIL_ON_ERROR).orNull,
        )
        val propertyAppKey = project.providers.gradleProperty(PerformanceSymbolUploadExtension.PROP_APP_KEY)
        val propertyBaseUrl = project.providers.gradleProperty(PerformanceSymbolUploadExtension.PROP_BASE_URL)

        project.plugins.withId("com.android.application") {
            val androidComponents = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
            // 只有整个构建类型能安全共享默认值时才修改 DSL，避免覆盖渠道配置。
            androidComponents.finalizeDsl { android ->
                if (!extension.uploadNativeSymbols.get() ||
                    !android.defaultConfig.ndk.debugSymbolLevel.isNullOrBlank() ||
                    android.productFlavors.any { !it.ndk.debugSymbolLevel.isNullOrBlank() }
                ) return@finalizeDsl

                // 有渠道时，白名单中的完整变体名只能在 onVariants 阶段匹配。
                val sharedNames = if (android.productFlavors.isEmpty()) {
                    extension.enabledVariants.getOrElse(emptySet())
                } else emptySet()
                android.buildTypes.configureEach { buildType ->
                    // 显式全局开关和非调试默认值适用于该构建类型的所有渠道。
                    val enabledForAll = SymbolUploadConfigValidator.isVariantEnabled(
                        buildType.name, buildType.isDebuggable, propertyEnabled, extension.enabled.orNull, sharedNames,
                    )
                    if (enabledForAll && buildType.ndk.debugSymbolLevel.isNullOrBlank()) {
                        buildType.ndk.debugSymbolLevel = DEFAULT_NATIVE_DEBUG_SYMBOL_LEVEL
                        project.logger.info("[PerformanceSymbolUpload] 构建类型 {} 默认启用 FULL", buildType.name)
                    }
                }
            }
            androidComponents.onVariants(androidComponents.selector().all()) { variant ->
                val variantName = variant.name
                // AGP 7.4 的 Variant 未公开调试标记，回退到对应构建类型的最终配置。
                val debuggable = try {
                    variant.debuggable
                } catch (_: NoSuchMethodError) {
                    project.extensions.getByType(ApplicationExtension::class.java)
                        .buildTypes.getByName(requireNotNull(variant.buildType)).isDebuggable
                }
                val enabled = SymbolUploadConfigValidator.isVariantEnabled(
                    variantName = variantName,
                    debuggable = debuggable,
                    propertyEnabled = propertyEnabled,
                    extensionEnabled = extension.enabled.orNull,
                    enabledVariants = extension.enabledVariants.getOrElse(emptySet()),
                )

                if (!enabled) {
                    project.logger.info(
                        "[PerformanceSymbolUpload] 变体 {}（debuggable={}）未启用，跳过 buildId 注入与上传任务挂载",
                        variantName,
                        debuggable,
                    )
                    return@onVariants
                }

                val capitalized = variantName.replaceFirstChar { it.uppercaseChar() }
                val mainOutput = variant.outputs.firstOrNull {
                    it.outputType == VariantOutputConfiguration.OutputType.SINGLE
                } ?: variant.outputs.firstOrNull()

                // 资源处理也会执行 Manifest 转换，只能把中间标识写入 intermediates。
                val pendingId = project.layout.buildDirectory.file(
                    "intermediates/performance-symbol-upload/$variantName/build-id.txt",
                )
                // 每个变体只保留最后一次打包的标识和符号，补传不再读取可变的 R8 工作目录。
                val published = project.layout.buildDirectory.dir("outputs/performance-symbol-upload/$variantName")
                // 关闭混淆时即使 outputs 里残留旧文件，也没有可归属当前包的 mapping。
                val mapping = if (variant.isMinifyEnabled && extension.uploadMapping.get()) {
                    variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE)
                } else null
                // 注入任务仅处理 Manifest，不依赖上传或打包任务。
                val injectTaskName = "inject${capitalized}PerformanceBuildId"
                val injectTask = project.tasks.register(
                    injectTaskName,
                    InjectPerformanceBuildIdTask::class.java,
                ) { task ->
                    task.description = "为 $variantName 变体生成并向 AndroidManifest 注入构建标识 BUILD_ID。"
                    task.variantName.set(variantName)
                    if (mainOutput != null) {
                        task.versionName.set(mainOutput.versionName.map { it.orEmpty() })
                        task.versionCode.set(mainOutput.versionCode.map { it ?: 0 })
                    } else {
                        task.versionName.set("")
                        task.versionCode.set(0)
                    }
                    task.configuredBuildId.set(extension.buildId)
                    task.buildIdOutputFile.set(pendingId)
                }

                variant.artifacts.use(injectTask)
                    .wiredWithFiles(
                        InjectPerformanceBuildIdTask::mergedManifest,
                        InjectPerformanceBuildIdTask::updatedManifest,
                    )
                    .toTransform(SingleArtifact.MERGED_MANIFEST)

                // 2. 注册显式上传任务 upload<Variant>ApmSymbols。
                val uploadTaskName = "upload${capitalized}ApmSymbols"
                val effectiveAutoUpload = propertyAutoUpload ?: extension.autoUpload.get()
                val effectiveFailOnError = propertyFailOnError ?: extension.failOnError.get()
                val effectiveAppKey = propertyAppKey.orElse(extension.appKey)
                val effectiveBaseUrl = propertyBaseUrl.orElse(extension.baseUrl)
                // 按 AGP 优先级读取本变体的最终配置，不能借用其他渠道的设置。
                val android = project.extensions.getByType(ApplicationExtension::class.java)
                val nativeLevel = android.buildTypes.getByName(requireNotNull(variant.buildType)).ndk.debugSymbolLevel
                    ?: variant.productFlavors.firstNotNullOfOrNull { (_, name) ->
                        android.productFlavors.getByName(name).ndk.debugSymbolLevel
                    }
                    ?: android.defaultConfig.ndk.debugSymbolLevel
                // NONE 必须忽略旧 ZIP，即使此次 AGP 没有执行清理任务。
                val uploadNativeEnabled = extension.uploadNativeSymbols.get() && !nativeLevel.equals("NONE", true)

                val assembleTaskName = "assemble$capitalized"
                val bundleTaskName = "bundle$capitalized"
                val mergeNativeTaskName = "merge${capitalized}NativeDebugMetadata"
                val extractNativeTaskName = "extract${capitalized}NativeDebugMetadata"
                val extractSymbolTablesTaskName = "extract${capitalized}NativeSymbolTables"

                val uploadTask = project.tasks.register(
                    uploadTaskName,
                    UploadApmSymbolsTask::class.java,
                ) { task ->
                    task.description = "上传 $variantName 变体的 R8 mapping 与原生 SO 调试符号包到 APM 服务端。"
                    task.variantName.set(variantName)
                    task.baseUrl.set(effectiveBaseUrl)
                    task.appKey.set(effectiveAppKey)
                    task.failOnError.set(effectiveFailOnError)
                    task.uploadMapping.set(extension.uploadMapping)
                    task.uploadNativeSymbols.set(uploadNativeEnabled)
                    task.maxRetries.set(extension.maxRetries)
                    task.connectTimeoutSeconds.set(extension.connectTimeoutSeconds)
                    task.requestTimeoutSeconds.set(extension.requestTimeoutSeconds)
                    // 使用纯路径而非带任务生产依赖的 Provider，确保单独重跑上传任务时复用既有 build-id.txt。
                    task.buildIdFile.set(published.map { it.file("build-id.txt") })
                    task.mappingFile.set(published.map { it.file("mapping.txt") })
                    task.nativeSymbolsZipFile.set(published.map { it.file("native-debug-symbols.zip") })
                    // 仅声明执行顺序（mustRunAfter）而不添加强依赖，确保单独重跑上传不触发重新打包或重新生成 buildId。
                    task.mustRunAfter(
                        injectTask,
                        project.tasks.matching {
                            it.name == assembleTaskName ||
                                it.name == bundleTaskName ||
                                it.name == mergeNativeTaskName ||
                                it.name == extractNativeTaskName ||
                                it.name == extractSymbolTablesTaskName
                        },
                    )
                }

                // 补传可能发生在宿主已切换版本之后，必须保存本次产物的包名与版本。
                val packageName = variant.applicationId
                val versionName = mainOutput?.versionName
                // 共享构建类型不能改写时，只归档本变体的完整调试数据，不改变其他变体的任务图。
                val isolatedZip = if (uploadNativeEnabled && nativeLevel.isNullOrBlank()) {
                    project.tasks.register("zip${capitalized}ApmNativeSymbols", Zip::class.java) { zip ->
                        zip.description = "归档 $variantName 的完整原生符号供 APM 上传"
                        zip.destinationDirectory.set(project.layout.buildDirectory.dir(
                            "intermediates/performance-symbol-upload/$variantName/native",
                        ))
                        zip.archiveFileName.set("native-debug-symbols.zip")
                        // AGP 输出为 <ABI>/<库名>.so.dbg，无原生库时让 Gradle 按 NO-SOURCE 处理。
                        zip.from(project.tasks.matching { it.name == extractNativeTaskName })
                        zip.include("**/*.so.dbg")
                        zip.includeEmptyDirs = false
                        zip.isPreserveFileTimestamps = false
                        zip.isReproducibleFileOrder = true
                    }
                } else null
                // APK、AAB 和补传都使用选定的同一份归档，禁止回退到其他级别的历史包。
                val nativeZip = isolatedZip?.flatMap { it.archiveFile } ?: project.layout.buildDirectory.file(
                    "outputs/native-debug-symbols/$variantName/native-debug-symbols.zip",
                )
                project.tasks.matching {
                    it.name == assembleTaskName || it.name == bundleTaskName
                }.configureEach { packageTask ->
                    // 仅使用已注册的 AGP 生产任务，避免关闭调试符号后拿到历史 ZIP。
                    val mergeNative = uploadNativeEnabled && when {
                        isolatedZip != null -> extractNativeTaskName in project.tasks.names
                        else -> mergeNativeTaskName in project.tasks.names
                    }
                    if (mergeNative) {
                        packageTask.dependsOn(isolatedZip ?: mergeNativeTaskName)
                        project.logger.info("[PerformanceSymbolUpload] {} 原生符号级别：{}",
                            variantName, nativeLevel ?: DEFAULT_NATIVE_DEBUG_SYMBOL_LEVEL)
                    }
                    // 即使关闭自动上传，也应为显式补传保存打包结果。
                    packageTask.doLast { completed ->
                        // 该目录由当前变体独占，避免与其他变体互相覆盖。
                        val directory = published.get().asFile
                        directory.mkdirs()
                        // 先使旧标识失效，全部文件就绪后再发布新标识，避免中断后混用两次产物。
                        val marker = directory.resolve("build-id.txt")
                        Files.deleteIfExists(marker.toPath())
                        saveSymbol(mapping?.orNull?.asFile, directory.resolve("mapping.txt"))
                        saveSymbol(nativeZip.get().asFile.takeIf { mergeNative }, directory.resolve("native-debug-symbols.zip"))
                        // 属性文件仅保存公开构建信息，不包含服务地址或凭据。
                        val identity = Properties().apply {
                            setProperty("packageName", packageName.get())
                            setProperty("appVersion", versionName?.orNull.orEmpty())
                        }
                        directory.resolve("identity.properties").outputStream().use { identity.store(it, null) }
                        pendingId.get().asFile.copyTo(marker)
                        completed.logger.lifecycle("[PerformanceSymbolUpload] 已保存 {} 打包标识及可补传符号", variantName)
                    }
                    if (effectiveAutoUpload) packageTask.finalizedBy(uploadTask)
                }
                if (effectiveAutoUpload) {
                    project.logger.info(
                        "[PerformanceSymbolUpload] 已为变体 {} 挂载自动上传任务 {}（autoUpload=true, failOnError={}）",
                        variantName,
                        uploadTaskName,
                        effectiveFailOnError,
                    )
                } else {
                    project.logger.info(
                        "[PerformanceSymbolUpload] 已为变体 {} 注册显式上传任务 {}（autoUpload=false，需手动执行）",
                        variantName,
                        uploadTaskName,
                    )
                }
            }
        }
    }

    /** 仅保留当前包实际生成的非空符号文件，清理上一次打包的过期副本。 */
    private fun saveSymbol(source: File?, target: File) {
        if (source != null && source.isFile && source.length() > 0) {
            source.copyTo(target, overwrite = true)
        } else {
            Files.deleteIfExists(target.toPath())
        }
    }

    /** 插件内部常量。 */
    companion object {
        /** 宿主未显式配置 `ndk.debugSymbolLevel` 时，为启用构建类型默认设置的原生调试符号级别。 */
        const val DEFAULT_NATIVE_DEBUG_SYMBOL_LEVEL: String = "FULL"
    }
}
