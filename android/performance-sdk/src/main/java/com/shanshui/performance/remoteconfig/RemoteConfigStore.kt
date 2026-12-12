package com.shanshui.performance.remoteconfig

import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.shanshui.performance.core.AtomicFileWriter
import com.shanshui.performance.network.TransportSession
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** 负责本地远程配置缓存文件的原子读写与损坏容错。 */
internal class RemoteConfigStore(
    /** 缓存目标文件。 */
    private val cacheFile: File,
    /** JSON 序列化器。 */
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create(),
) {
    /** 同步读取本地缓存；文件不存在或内容损坏时返回 null。 */
    @Synchronized
    fun read(): CachedRemoteConfig? {
        if (!cacheFile.isFile) {
            return null
        }
        return try {
            require(cacheFile.length() <= RemoteConfigJson.MAX_BYTES) { "本地配置缓存过大" }
            val raw = cacheFile.readText(StandardCharsets.UTF_8)
            /** 已通过结构、字段、类型和范围校验的缓存。 */
            val parsed = RemoteConfigJson.parseCache(raw)
            logInfo("读取本地远程配置缓存成功：version=${parsed.version}, customized=${parsed.customized}")
            parsed
        } catch (throwable: Throwable) {
            logWarn("读取本地远程配置缓存失败：${throwable.javaClass.simpleName}")
            null
        }
    }

    /** 以原子替换方式写入最新远程配置缓存。 */
    @Synchronized
    fun write(cached: CachedRemoteConfig) {
        val json = gson.toJson(cached)
        AtomicFileWriter.write(cacheFile, json)
        logInfo("写入本地远程配置缓存成功：version=${cached.version}, customized=${cached.customized}")
    }

    /** 记录信息日志（JVM 单测环境下安全忽略 Android Log stub 异常）。 */
    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    /** 记录告警日志（JVM 单测环境下安全忽略 Android Log stub 异常）。 */
    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    /** 日志常量。 */
    companion object {
        /** 日志标签。 */
        private const val TAG = "RemoteConfigStore"

        /** 每个服务地址和 App Key 独立读写缓存及 ETag，文件名只保存不可逆指纹。 */
        fun forSession(noBackupFilesDir: File, session: TransportSession): RemoteConfigStore {
            /** 规范化后的服务地址和本次会话认证密钥。 */
            val source = "${session.retrofit.baseUrl()}\u0000${session.config.appKey}"
            /** 固定长度的缓存文件名组成部分。 */
            val fingerprint = MessageDigest.getInstance("SHA-256")
                .digest(source.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return RemoteConfigStore(File(noBackupFilesDir, "performance-sdk/remote-config/$fingerprint.json"))
        }
    }
}
