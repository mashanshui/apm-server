package com.shanshui.performance

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.network.TransportSession
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST
import java.io.File
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 区分关闭、未命中采样、安装失败及实际生效。 */
internal fun healthStates(merged: PerformanceConfig, effective: PerformanceConfig,
    jvm: Boolean, native: Boolean, anr: Boolean): Map<String, String> {
    /** 先判断开关，再判断运行结果。 */
    fun state(enabled: Boolean, sampled: Boolean, installed: Boolean) = when {
        !enabled -> "disabled"
        !sampled -> "sampled_out"
        installed -> "enabled"
        else -> "failed"
    }
    return mapOf(
        "jvm" to state(merged.crash.enabled, effective.crash.enabled, jvm),
        "native" to state(merged.crash.enabled && merged.crash.nativeEnabled, effective.crash.enabled, native),
        "anr" to state(merged.anr.enabled && merged.anr.uploadEnabled, effective.anr.enabled, anr),
    )
}

/** 与后端上海自然日对齐，当前观测窗口无夏令时。 */
internal fun healthDay(time: Long) = (time + 28800000L) / 86400000L

/** 主进程由 core 判定，无法识别时两个身份不同。 */
internal fun observesMain(enabled: Boolean, session: String, process: String) = enabled && session == process

/** 仅在首次可见及跨日时产生观测。 */
internal class HealthVisibility {
    /** 可见窗口数量。 */
    var windows = 0
        private set
    /** 已入队的日期。 */
    private var last = -1L

    /** 维护分屏、旋转和跨日状态。 */
    fun update(delta: Int, time: Long): Boolean {
        windows = maxOf(0, windows + delta)
        if (windows == 0 || healthDay(time) <= last) return false
        last = healthDay(time)
        return true
    }
}

/** 淘汰历史目标与当前目标的超限记录，无权跨目标上传。 */
internal fun trimHealthFiles(root: File, now: Long): Int {
    // 所有目标共用一个磁盘上限。
    var bytes = 0L
    // 清理成功条数。
    var dropped = 0
    root.walk().maxDepth(2).filter { it.extension == "json" }.sortedByDescending { it.name }
        .forEachIndexed { i, file ->
            bytes += file.length()
            if (i >= 512 || bytes > 1048576 || file.lastModified() <= now - 2592000000L) {
                if (file.delete()) dropped++
            }
        }
    return dropped
}

/** 复用共享 gzip 会话。 */
internal interface HealthApi {
    /** 单事件批次避免不完整确认误删其他记录。 */
    @Headers("X-Schema-Version: 2", "Content-Type: application/json")
    @POST("ingest/v1/batches")
    fun send(@Body batch: JsonObject): Call<JsonObject>
}

/** 校验响应与批次严格对应，仅明确成功、重复或永久拒绝允许出队。 */
internal fun healthAcknowledged(body: JsonObject, request: String, id: String): Boolean {
    // Gson 的 asBoolean 和 asInt 会宽松转换字符串或截断小数，不能作为确认依据。
    if (body["requestId"] != com.google.gson.JsonPrimitive(request) || body["retryable"]?.toString() != "false") return false
    if (listOf("accepted", "duplicate", "rejected").any { body[it]?.toString() !in listOf("0", "1") }) return false
    // 确认数必须与单事件批次一致。
    val accepted = body["accepted"].asInt
    // 重复确认。
    val duplicate = body["duplicate"].asInt
    // 永久拒绝计数。
    val rejected = body["rejected"].asInt
    if (accepted !in 0..1 || duplicate !in 0..1 || accepted + duplicate + rejected != 1) return false
    if (rejected == 0) return body.getAsJsonArray("errors")?.size() == 0
    // 永久拒绝必须定位原事件。
    val errors = body.getAsJsonArray("errors") ?: return false
    return rejected == 1 && errors.size() > 0 && errors.all {
        it.asJsonObject.run { get("index")?.toString() == "0" && get("eventId") == com.google.gson.JsonPrimitive(id) && get("retryable")?.toString() == "false" }
    }
}

/** 仅主线程维护可见状态；后台串行持久化和发送。 */
internal class HealthReporter(
    /** 生命周期来源。 */ private val app: Application,
    /** 当前进程共享身份。 */ private val context: PerformanceEventContext,
    /** 借用传输会话。 */ session: TransportSession,
    /** 本次初始化快照。 */ private val states: Map<String, String>,
    /** 目标隔离摘要。 */ private val target: String,
) : Application.ActivityLifecycleCallbacks {
    /** 与 core 的进程身份保持同一生命周期。 */
    private companion object {
        /** 跨实例串行化落盘与撤权，空闲时回收线程。 */
        val disk = java.util.concurrent.ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue<Runnable>())
        /** 同一进程关闭后重新初始化也只提交一次当日可见。 */
        val lastForeground = java.util.concurrent.atomic.AtomicReference<Pair<String, Long>>()
        /** 已提交的启动。 */
        val lastSession = java.util.concurrent.atomic.AtomicReference<String>()
    }

    /** 上传接口。 */
    private val api = session.retrofit.create(HealthApi::class.java)
    /** 多窗口可见状态。 */
    private val visibility = HealthVisibility()
    /** 日切调度。 */
    private val main = Handler(Looper.getMainLooper())
    /** 仅前台定时复核，兼顾深度休眠后恢复。 */
    private val tick = Runnable { checkDay() }
    /** 当前是否停止。 */
    @Volatile private var stopped = false
    /** 撤权后禁止晚到的持久化。 */
    @Volatile private var revoked = false
    /** 当前网络调用。 */
    @Volatile private var sending: Call<JsonObject>? = null
    /** 认证失败等待下一次初始化。 */
    private var blocked = false
    /** 单调时钟退避截止。 */
    private var nextAttempt = 0L
    /** 失败退避秒数。 */
    private var delay = 5L
    /** 等待上一实例的写入、撤权清理和本次过期检查完成。 */
    @Volatile private var ready = false
    /** 串行网络线程，延迟任务在关闭后不执行。 */
    private val worker = ScheduledThreadPoolExecutor(1).apply {
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    /** 持久化目录在后台解析。 */
    private val directory by lazy { File(app.noBackupFilesDir, "apm-health/$target") }

    /** 仅注册一次。 */
    fun start(time: Long) {
        disk.execute {
            if (stopped) return@execute
            runCatching {
                // 重开时可能没有新启动事件，重放前也必须执行保留期检查。
                val dropped = trimHealthFiles(checkNotNull(directory.parentFile), System.currentTimeMillis())
                if (dropped > 0) Log.w("Health", "重放前淘汰数量=$dropped")
                ready = true
                flush()
            }.onFailure { Log.w("Health", "观测队列检查失败") }
        }
        app.registerActivityLifecycleCallbacks(this)
        // 同一进程反复 close / initialize 复用启动身份。
        if (lastSession.getAndSet(context.runtimeIdentity.sessionId) != context.runtimeIdentity.sessionId) {
            enqueue("start", time)
        }
        Log.i("Health", "主进程观测已启动")
    }

    /** 退出时保留未确认数据，撤权时清理本应用所有历史目标。 */
    fun stop(clear: Boolean) {
        stopped = true
        if (clear) revoked = true
        main.removeCallbacks(tick)
        app.unregisterActivityLifecycleCallbacks(this)
        sending?.cancel()
        if (clear) disk.execute {
            if (directory.parentFile?.deleteRecursively() == true) Log.i("Health", "观测已清理")
            else Log.w("Health", "观测清理失败")
        }
        worker.shutdown()
    }

    /** 异步刷新。 */
    fun flush() {
        if (ready && !stopped) runCatching { worker.execute { drain() } }
    }

    /** 日切或恢复可见时复核，旋转不会重复上报。 */
    private fun checkDay(delta: Int = 0) {
        main.removeCallbacks(tick)
        if (stopped) return
        // 当前墙钟日期。
        val now = System.currentTimeMillis()
        if (visibility.update(delta, now)) {
            // 窗口计数随实例重置，观测身份跨实例去重。
            val key = context.runtimeIdentity.sessionId to healthDay(now)
            if (lastForeground.getAndSet(key) != key) enqueue("foreground", now)
        }
        if (visibility.windows > 0) main.postDelayed(tick, minOf(3600000L, (healthDay(now) + 1) * 86400000L - 28800000L - now))
    }

    /** 生成不可变信封并原子替换临时文件。 */
    private fun enqueue(kind: String, time: Long) {
        if (stopped) return
        runCatching { disk.execute {
            if (revoked) return@execute
            runCatching {
                // 客户端和服务端共同使用 UUID v4。
                val id = UUID.randomUUID().toString()
                // 采集时的包信息。
                val meta = context.applicationMetadata
                // 使用 JSON 显式字段名避免混淆。
                val event = JsonObject().apply {
                    addProperty("schemaVersion", 2)
                    addProperty("eventId", id)
                    addProperty("eventType", "health_observation")
                    addProperty("occurredAt", time)
                    addProperty("sessionId", context.runtimeIdentity.sessionId)
                    addProperty("processId", context.runtimeIdentity.processId)
                    addProperty("anonymousDeviceId", context.anonymousDeviceId)
                    addProperty("packageName", meta.packageName)
                    addProperty("appVersion", meta.versionName)
                    addProperty("versionCode", meta.versionCode)
                    addProperty("buildId", context.buildId)
                    addProperty("environment", context.environment)
                    addProperty("channel", context.channel)
                    addProperty("osVersion", Build.VERSION.RELEASE)
                    addProperty("deviceModel", Build.MODEL)
                    add("health", JsonObject().apply {
                        addProperty("kind", kind)
                        states.forEach { (key, value) -> addProperty(key, value) }
                    })
                }
                directory.mkdirs()
                // 同目录原子提交。
                val tmp = File(directory, "pending.tmp")
                tmp.outputStream().use { it.write(event.toString().toByteArray()); it.fd.sync() }
                check(tmp.renameTo(File(directory, "$time-$id.json")))
                // 清理全部目标，但不向当前地址发送其他目标事件。
                val dropped = trimHealthFiles(checkNotNull(directory.parentFile), System.currentTimeMillis())
                if (dropped > 0) Log.w("Health", "观测淘汰数量=$dropped")
                Log.i("Health", "观测入队 $kind")
            }.onFailure { Log.w("Health", "观测入队失败") }
            flush()
        } }.onFailure { Log.w("Health", "观测线程已停止") }
    }

    /** 每次发送一条并让出串行线程给新采集，失败时保留原始文件。 */
    private fun drain() {
        if (stopped || blocked || android.os.SystemClock.elapsedRealtime() < nextAttempt) return
        // 单次请求允许服务端延长退避。
        var retry = delay
        runCatching {
            // 最早的待确认事件。
            val file = directory.listFiles()?.filter { it.extension == "json" }?.minByOrNull { it.name } ?: return
            // 隔离无法解析的本地记录。
            val event = runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull()
            if (event == null || !event.has("eventId")) {
                check(file.delete())
                Log.w("Health", "丢弃损坏观测")
                flush()
                return
            }
            // 请求 ID 与事件 ID 独立。
            val request = UUID.randomUUID().toString()
            // 保留请求句柄以便撤权取消。
            val call = api.send(JsonObject().apply {
                addProperty("requestId", request)
                add("events", com.google.gson.JsonArray().apply { add(event) })
            })
            sending = call
            if (stopped) return
            // 只有确定确认时才删除事件。
            val response = call.execute()
            sending = null
            response.errorBody()?.close()
            if (response.code() in listOf(401,403)) {
                blocked = true
                Log.w("Health", "认证失败，暂停发送")
                return
            }
            retry = maxOf(retry, response.headers()["Retry-After"]?.toLongOrNull() ?: 0L)
            if (response.code() !in listOf(400,413,422)) {
                check(response.isSuccessful && healthAcknowledged(checkNotNull(response.body()), request, event["eventId"].asString))
            }
            if (response.code() != 200 || response.body()?.get("rejected")?.asInt == 1) {
                Log.w("Health", "观测被永久拒绝 HTTP " + response.code())
            }
            check(!file.exists() || file.delete())
            delay = 5
            Log.i("Health", "观测出队 HTTP " + response.code())
            flush()
        }.onFailure {
            if (!stopped) {
                delay = minOf(delay * 2, 300L)
                nextAttempt = android.os.SystemClock.elapsedRealtime() + retry.coerceAtMost(86400L) * 1000
                Log.w("Health", "观测尚未确认，稍后重试")
                runCatching { worker.schedule({ drain() }, retry.coerceAtMost(86400L), TimeUnit.SECONDS) }
            }
        }
    }

    /** 首次可见。 */
    override fun onActivityStarted(activity: Activity) { checkDay(1) }
    /** 最后一个窗口隐藏时停止计时。 */
    override fun onActivityStopped(activity: Activity) {
        checkDay(-1)
    }
    /** 休眠恢复校正。 */
    override fun onActivityResumed(activity: Activity) = checkDay()
    /** 创建尚未可见。 */
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    /** 暂停仍可能可见。 */
    override fun onActivityPaused(activity: Activity) = Unit
    /** 保存状态不改变计数。 */
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    /** 销毁不重复扣减。 */
    override fun onActivityDestroyed(activity: Activity) = Unit
}
