package com.shanshui.performance

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** 只触发生命周期的测试窗口。 */
class HealthTestActivity : Activity()

/** 主进程端到端验证，不依赖 Crash 产生启动事件。 */
class HealthDeviceTest {
    /** 模拟服务拒绝后补传，或使用测试应用私有目录中一次性凭据联调。 */
    @Test fun observesForeground() {
        // 当前测试进程。
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as Application
        // 显式指定联调时才读取临时文件。
        val external = InstrumentationRegistry.getArguments().getString("healthLocal") == "true"
        val server = MockWebServer()
        if (!external) {
            server.start()
            server.enqueue(MockResponse().setResponseCode(503))
        }
        // 测试环境不读取宿主密钥。
        val key = if (external) File(app.filesDir,"health.key").readText().trim() else "test-health"
        val base = if (external) "http://127.0.0.1:19283/" else server.url("/").toString()
        val config = PerformanceConfig(service = ServiceConfig(baseUrl = base, remoteConfigEnabled = false),
            crash = CrashConfig(enabled = external, nativeEnabled = false), healthEnabled = true,
            jank = JankConfig(enabled = false), fps = FpsConfig(enabled = false),
            memory = MemoryConfig(enabled = false), memoryLeak = MemoryLeakConfig(enabled = false))
        lateinit var sdk: PerformanceSdk
        instrumentation.runOnMainSync { sdk = PerformanceSdk.initialize(app,key,config) }
        try {
            assertSame(sdk, PerformanceSdk.initialize(app,key,config))
            // 模拟首次上传失败，重启 SDK 后应复用文件。
            if (!external) {
                val first = requireNotNull(server.takeRequest(10, TimeUnit.SECONDS))
                assertEquals("gzip",first.getHeader("Content-Encoding"))
                val body = JSONObject(GZIPInputStream(first.body.inputStream()).bufferedReader().readText())
                assertEquals("start",body.getJSONArray("events").getJSONObject(0).getJSONObject("health").getString("kind"))
                // 退避期间释放网络会话，模拟重开恢复。
                instrumentation.runOnMainSync {
                    sdk.close()
                    sdk = PerformanceSdk.initialize(app,key,config)
                }
                val retry = requireNotNull(server.takeRequest(12,TimeUnit.SECONDS))
                val retried = JSONObject(GZIPInputStream(retry.body.inputStream()).bufferedReader().readText())
                assertEquals(body.getJSONArray("events").toString(),retried.getJSONArray("events").toString())
                server.enqueue(MockResponse().setBody(ack(retried)))
            }
            val activity = instrumentation.startActivitySync(Intent(app, HealthTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.waitForIdleSync()
            if (!external) {
                val request = requireNotNull(server.takeRequest(10,TimeUnit.SECONDS))
                val json = JSONObject(GZIPInputStream(request.body.inputStream()).bufferedReader().readText())
                val health = json.getJSONArray("events").getJSONObject(0).getJSONObject("health")
                assertEquals("foreground",health.getString("kind"))
                assertEquals("disabled",health.getString("jvm"))
                server.enqueue(MockResponse().setBody(ack(json)))
            }
            instrumentation.runOnMainSync { activity.finish() }
            // 等待后台确认，检查无待发数据。
            Thread.sleep(2000)
            assertFalse(File(app.noBackupFilesDir,"apm-health").walk().any { it.extension == "json" })
            if (!external) {
                // 同一进程当天再次创建窗口不能产生新的启动或前台观测。
                instrumentation.runOnMainSync {
                    sdk.close()
                    sdk = PerformanceSdk.initialize(app,key,config)
                }
                // 再次进入前台。
                val again = instrumentation.startActivitySync(Intent(app, HealthTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                instrumentation.waitForIdleSync()
                assertNull(server.takeRequest(1,TimeUnit.SECONDS))
                instrumentation.runOnMainSync { again.finish() }
            }
            // 模拟待确认的历史记录，撤权后应清理目录。
            val pending = File(app.noBackupFilesDir,"apm-health/old/old.json")
            pending.parentFile!!.mkdirs()
            pending.writeText("{}")
            // 先关闭再撤权也必须清理，重复调用不能抛出线程池拒绝异常。
            instrumentation.runOnMainSync { sdk.close() }
            sdk.revokeHealth()
            sdk.revokeHealth()
            val deadline = android.os.SystemClock.elapsedRealtime()+3000
            while (pending.exists() && android.os.SystemClock.elapsedRealtime()<deadline) Thread.sleep(20)
            assertFalse(pending.exists())
        } finally {
            instrumentation.runOnMainSync { sdk.close() }
            if (!external) server.shutdown()
        }
    }

    /** 确认单条批次。 */
    private fun ack(json: JSONObject) = """{"requestId":"${json.getString("requestId")}","accepted":1,"duplicate":0,"rejected":0,"retryable":false,"errors":[]}"""
}
