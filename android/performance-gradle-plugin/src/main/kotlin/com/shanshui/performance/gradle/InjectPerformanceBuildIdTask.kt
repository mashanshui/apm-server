package com.shanshui.performance.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * 在启用变体的 `SingleArtifact.MERGED_MANIFEST` 转换阶段生成并注入构建标识 `buildId`，
 * 本任务只写中间文件，成功打包后才更新补传目录。
 */
abstract class InjectPerformanceBuildIdTask : DefaultTask() {

    /** 当前构建变体名称（用于日志输出）。 */
    @get:Input
    abstract val variantName: Property<String>

    /** 当前变体的 versionName。 */
    @get:Input
    abstract val versionName: Property<String>

    /** 当前变体的 versionCode。 */
    @get:Input
    abstract val versionCode: Property<Int>

    /** 宿主显式配置的固定 buildId；为空时每次打包重新生成独立标识。 */
    @get:Input
    @get:Optional
    abstract val configuredBuildId: Property<String>

    /** AGP 合并后的输入 AndroidManifest.xml。 */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mergedManifest: RegularFileProperty

    /** 注入 `<meta-data>` 后的输出 AndroidManifest.xml。 */
    @get:OutputFile
    abstract val updatedManifest: RegularFileProperty

    /** 仅供本次打包和 APK 元数据导出的中间构建标识。 */
    @get:OutputFile
    abstract val buildIdOutputFile: RegularFileProperty

    init {
        // 未指定固定 buildId 时每次打包都生成新标识，保证同版本两次 Release 构建拥有独立 buildId 且不触发 409。
        outputs.upToDateWhen {
            val fixed = configuredBuildId.orNull
            !fixed.isNullOrBlank()
        }
    }

    /** 执行 buildId 决策、Manifest 注入与 `build-id.txt` 持久化。 */
    @TaskAction
    fun inject() {
        val explicit = configuredBuildId.orNull
        val resolvedBuildId = if (!explicit.isNullOrBlank()) {
            BuildIdGenerator.validate(explicit)
        } else {
            BuildIdGenerator.generate(
                versionName = versionName.get(),
                versionCode = versionCode.get(),
            )
        }

        val inputFile = mergedManifest.get().asFile
        val outputFile = updatedManifest.get().asFile
        BuildIdGenerator.injectIntoManifest(inputFile, outputFile, resolvedBuildId)

        val buildIdFile = buildIdOutputFile.get().asFile
        buildIdFile.parentFile?.mkdirs()
        buildIdFile.writeText(resolvedBuildId, Charsets.UTF_8)

        logger.lifecycle(
            "[PerformanceSymbolUpload] 已为变体 {} 注入构建标识 buildId={}，已写入 {}",
            variantName.get(),
            resolvedBuildId,
            buildIdFile.name,
        )
    }
}
