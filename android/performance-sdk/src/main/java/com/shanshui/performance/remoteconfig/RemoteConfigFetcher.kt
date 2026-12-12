package com.shanshui.performance.remoteconfig

import android.util.Log
import com.shanshui.performance.PerformanceConfig
import com.shanshui.performance.network.TransportSession
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.GET
import retrofit2.http.Header
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 面向服务端的 SDK 远程配置只读 Retrofit 接口。 */
internal interface RemoteConfigApi {
    /** 拉取应用级最新远程配置，支持 If-None-Match 304 协商。 */
    @GET("ingest/v1/sdk-config")
    fun fetchConfig(
        @Header("X-Package-Name") packageName: String,
        @Header("If-None-Match") ifNoneMatch: String?,
    ): Call<ResponseBody>
}

/** 负责后台异步拉取远程配置、严格校验并原子落盘，供下次冷启动生效。 */
internal class RemoteConfigFetcher(
    /** 复用共享传输会话创建的 Retrofit 接口。 */
    private val api: RemoteConfigApi,
    /** 本地远程配置缓存存储。 */
    private val store: RemoteConfigStore,
) {
    /** 复用共享传输会话构造默认拉取器。 */
    constructor(session: TransportSession, store: RemoteConfigStore) : this(
        api = session.retrofit.create(RemoteConfigApi::class.java),
        store = store,
    )

    /**
     * 在守护单线程中异步拉取一次远程配置，返回可取消/关闭的句柄。
     *
     * @param localConfig 宿主传入的本地配置（用于合并校验）
     * @param packageName 当前应用包名
     * @return 关闭时释放后台线程的句柄
     */
    fun startAsync(localConfig: PerformanceConfig, packageName: String): Closeable {
        val closed = AtomicBoolean(false)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "apm-sdk-remote-config").apply { isDaemon = true }
        }
        executor.execute {
            if (!closed.get()) {
                fetchOnce(localConfig, packageName)
            }
        }
        return Closeable {
            if (closed.compareAndSet(false, true)) {
                executor.shutdownNow()
            }
        }
    }

    /**
     * 同步执行一次配置拉取与校验落盘；任何异常均安全吞吐并保留旧缓存。
     *
     * @param localConfig 宿主本地配置
     * @param packageName 应用包名
     * @return 本次拉取是否成功更新或命中 304
     */
    internal fun fetchOnce(localConfig: PerformanceConfig, packageName: String): Boolean {
        return try {
            /** 只有能与当前宿主配置合并的缓存才参与 ETag 协商。 */
            val currentCached = store.read()?.takeIf { cached ->
                if (!cached.customized) {
                    true
                } else {
                    runCatching { RemoteConfigMerger.mergeStrict(localConfig, requireNotNull(cached.config)) }
                        .onFailure { logWarn("本地远程配置无法合并，不发送缓存版本号") }
                        .isSuccess
                }
            }
            val ifNoneMatch = currentCached?.let { "\"${it.version}\"" }
            val response = api.fetchConfig(packageName, ifNoneMatch).execute()
            when (response.code()) {
                304 -> {
                    logInfo("远程配置命中 304 Not Modified，保持当前缓存不变")
                    true
                }
                200 -> {
                    /** 尚未经过宽松 Gson 转换的原始响应。 */
                    val responseBody = response.body()
                    if (responseBody == null) {
                        logWarn("远程配置响应体为空，保留旧缓存")
                        return false
                    }
                    // 在 Gson DTO 转换前检查原始字段和类型，避免静默忽略或强制转换。
                    /** 完成结构、类型与范围校验的响应载荷。 */
                    val body = responseBody.use {
                        /** 限制实际读取字节数，兼容未知 Content-Length。 */
                        val source = it.source()
                        require(!source.request(RemoteConfigJson.MAX_BYTES + 1L)) { "远程配置响应过大" }
                        RemoteConfigJson.parseResponse(source.readUtf8())
                    }
                    if (body.customized) {
                        val sections = body.config
                        if (sections == null) {
                            logWarn("远程配置声明 customized=true 但 config 为空，保留旧缓存")
                            return false
                        }
                        // 在写入磁盘前先走一遍全量模块严格校验，防止脏数据影响下次冷启动。
                        RemoteConfigMerger.mergeStrict(localConfig, sections)
                    }
                    store.write(
                        CachedRemoteConfig(
                            schemaFormat = CachedRemoteConfig.CURRENT_SCHEMA_FORMAT,
                            version = body.version,
                            customized = body.customized,
                            config = if (body.customized) body.config else null,
                        ),
                    )
                    logInfo("远程配置拉取并落盘成功：version=${body.version}, customized=${body.customized}（下次冷启动生效）")
                    true
                }
                else -> {
                    logWarn("远程配置拉取返回非预期状态码：code=${response.code()}，保留旧缓存")
                    false
                }
            }
        } catch (throwable: Throwable) {
            logWarn("远程配置拉取或校验失败，保留旧缓存：${throwable.javaClass.simpleName}")
            false
        }
    }

    /** 记录信息日志。 */
    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    /** 记录告警日志。 */
    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    /** 日志常量。 */
    private companion object {
        /** 日志标签。 */
        const val TAG = "RemoteConfigFetcher"
    }
}
