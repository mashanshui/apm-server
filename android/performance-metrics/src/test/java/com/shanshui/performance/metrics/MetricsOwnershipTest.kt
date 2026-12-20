package com.shanshui.performance.metrics

import java.io.Closeable
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/** 共享所有权的竞态、失败回滚及代次隔离。 */
class MetricsOwnershipTest {
    /** 并发启动只创建一次；关闭期间重新启动要等旧任务退出。 */
    @Test fun singleOwner() {
        val gate = MetricsOwnership<String, Closeable>()
        val created = AtomicInteger()
        val closed = AtomicInteger()
        val closing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(6)
        try {
            assertThrows(IllegalStateException::class.java) { gate.acquire("first") { error("rollback") } }
            val owner = gate.acquire("a") {
                created.incrementAndGet()
                Closeable { closing.countDown(); finish.await(3, TimeUnit.SECONDS); closed.incrementAndGet() }
            }
            val borrowers = List(5) { pool.submit<MetricsOwnership.Lease<Closeable>> {
                gate.acquire("a") { error("不应重复创建") }
            } }.map { it.get() }
            borrowers.first().close()
            borrowers.first().close()
            assertNull(borrowers.first().value)
            assertSame(owner.value, borrowers.last().value)
            assertThrows(IllegalStateException::class.java) { gate.acquire("other") { error("conflict") } }
            val closingTask = pool.submit { owner.close() }
            assertTrue(closing.await(2, TimeUnit.SECONDS))
            assertNull(borrowers.last().value)
            val next = List(4) { pool.submit<MetricsOwnership.Lease<Closeable>> {
                gate.acquire("next") { created.incrementAndGet(); Closeable { closed.incrementAndGet() } }
            } }
            assertTrue(next.none { it.isDone })
            finish.countDown()
            closingTask.get()
            val handles = next.map { it.get() }
            borrowers.forEach { it.close() }
            owner.close()
            assertEquals(2, created.get())
            assertEquals(1, closed.get())
            assertTrue(handles.all { it.value === handles.first().value })
            handles.forEach { it.close() }
            assertEquals(2, closed.get())
        } finally { finish.countDown(); pool.shutdownNow() }
    }
}
