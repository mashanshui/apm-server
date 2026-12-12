package com.shanshui.performance.jank

import java.io.File

/** 在 Rhea 采集器未启动时恢复 1.0.4 写入的不备份卡顿产物。 */
internal class RheaPendingJankArtifacts(
    /** 宿主应用的不备份数据根目录。 */
    noBackupFilesDir: File,
    /** 仅保留现有采集配置允许的历史时长。 */
    private val ttlMillis: Long,
) : JankArtifactStore {
    /** Rhea 1.0.4 的卡顿 ZIP 目录，与调试堆栈产物共用。 */
    private val directory = File(noBackupFilesDir, "rhea/stack").canonicalFile

    /** 按生成时间恢复安全的卡顿 ZIP，忽略调试堆栈和未完成文件。 */
    override fun pendingArtifacts(): List<File> {
        /** 截止时间沿用 Rhea 的产物保留策略。 */
        val cutoff = System.currentTimeMillis() - ttlMillis
        return directory.listFiles().orEmpty()
            .filter(::isJankArtifact)
            .filterNot { it.lastModified() < cutoff && delete(it) }
            .sortedBy(File::lastModified)
    }

    /** 只删除已确认位于 Rhea 目录内的卡顿 ZIP。 */
    override fun delete(artifact: File): Boolean = isJankArtifact(artifact) && artifact.delete()

    /** 拒绝临时文件、调试文件以及指向目录外的文件。 */
    private fun isJankArtifact(artifact: File): Boolean =
        artifact.parentFile == directory && artifact.isFile &&
            FileJankUploadQueue.validArtifactName(artifact.name) &&
            runCatching { artifact.canonicalFile == artifact }.getOrDefault(false)
}
