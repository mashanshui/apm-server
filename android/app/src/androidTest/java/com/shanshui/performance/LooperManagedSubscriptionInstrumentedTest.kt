package com.shanshui.performance

import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 在真实 Looper 上验证受管引用和显式获取的实例相互独立。 */
@RunWith(AndroidJUnit4::class)
class LooperManagedSubscriptionInstrumentedTest {
    /** 相同监听器的多个句柄共享注册，最后释放时恢复其持有的挂接。 */
    @Test
    fun duplicateSubscriptionsReleaseOnlyAfterLastHandle() {
        val thread = HandlerThread("managed-looper-test").apply { start() }
        try {
            val begins = AtomicInteger()
            val listener = object : LooperMonitor.LooperListener {
                override fun onMessageBegin(log: String, beginNs: Long) { begins.incrementAndGet() }
                override fun onMessageEnd(log: String, beginNs: Long, endNs: Long) = Unit
            }
            val first = LooperMonitor.subscribe(thread.looper, listener)
            val second = LooperMonitor.subscribe(thread.looper, listener)
            awaitMessage(thread)
            assertEquals(LooperMonitor.AttachmentState.ATTACHED, first.attachmentState)
            val before = begins.get()
            first.close()
            first.close()
            awaitMessage(thread)
            assertTrue(begins.get() > before)
            second.close()
            assertEquals(LooperMonitor.AttachmentState.CLOSED, second.attachmentState)
        } finally {
            thread.quitSafely()
            thread.join(3_000)
        }
    }

    /** 存在显式获取的共享实例时，释放受管监听不会关闭该实例。 */
    @Test
    fun explicitOwnerSurvivesManagedRelease() {
        val thread = HandlerThread("external-looper-test").apply { start() }
        try {
            val monitor = LooperMonitor.of(thread.looper)
            val listener = object : LooperMonitor.LooperListener {
                override fun onMessageBegin(log: String, beginNs: Long) = Unit
                override fun onMessageEnd(log: String, beginNs: Long, endNs: Long) = Unit
            }
            val subscription = LooperMonitor.subscribe(thread.looper, listener)
            awaitMessage(thread)
            subscription.close()
            assertEquals(LooperMonitor.AttachmentState.ATTACHED, monitor.attachmentState)
            assertEquals(0, monitor.listenerCount)
            monitor.close()
        } finally {
            thread.quitSafely()
            thread.join(3_000)
        }
    }

    /** 等待目标线程处理已排队的安装和测试消息。 */
    private fun awaitMessage(thread: HandlerThread) {
        val done = CountDownLatch(1)
        Handler(thread.looper).post { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }
}
