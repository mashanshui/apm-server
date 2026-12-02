package com.shanshui.performance.memory.oom

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kwai.koom.javaoom.monitor.analysis.AnalysisReceiver
import com.shanshui.performance.memory.leak.LeakReportSink
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证 KOOM 分析失败不会进入 APM 的报告接收链路。 */
@RunWith(AndroidJUnit4::class)
class AnalysisFailureInstrumentedTest {
    /** 失败结果只触发失败回调，不调用 APM 持久队列。 */
    @Test
    fun failedAnalysisDoesNotEnqueueReport() {
        val writes = AtomicInteger()
        val failure = CountDownLatch(1)
        val sink = object : LeakReportSink {
            /** 记录意外的队列写入。 */
            override fun enqueueReport(file: File, content: String): Boolean {
                writes.incrementAndGet()
                return true
            }

            /** 测试替身没有待释放资源。 */
            override fun close() = Unit
        }
        val receiver = KoomReportReceiver(sink) { }
        val analysis = AnalysisReceiver().apply {
            setResultCallBack(object : AnalysisReceiver.ResultCallBack {
                /** 只有成功分支才会转交报告。 */
                override fun onSuccess() { receiver.upload(File("unused.json"), "{}") }

                /** 记录失败结果。 */
                override fun onError() { failure.countDown() }
            })
        }

        analysis.send(AnalysisReceiver.RESULT_CODE_FAIL, null)

        assertTrue(failure.await(5, TimeUnit.SECONDS))
        assertEquals(0, writes.get())
    }
}
