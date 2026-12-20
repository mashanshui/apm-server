package com.shanshui.performance.metrics

import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/** 同一代初始化和关闭期间只发布等待信号，资源操作在锁外执行。 */
internal class MetricsOwnership<K, T : Closeable> {
    /** 保护代次与等待信号。 */
    private val lock = Any()
    /** 正在初始化、服务或关闭的唯一一代。 */
    private var current: Generation<K, T>? = null

    /** 每代持有身份、资源和独立完成信号。 */
    private class Generation<K, T>(
        /** 生效配置。 */ val key: K,
    ) {
        /** 初始化或关闭完成后唤醒。 */
        var transition: CountDownLatch? = CountDownLatch(1)
        /** 初始化完成时发布，关闭开始时撤回。 */
        @Volatile var value: T? = null
    }

    /** 句柄只观察本代资源，借用方无权释放。 */
    class Lease<T>(
        /** 当前代资源读取。 */ private val read: () -> T?,
        /** 仅所有者提供关闭动作。 */ private val release: () -> Unit,
    ) : Closeable {
        /** 本句柄的独立关闭状态。 */
        private val closed = AtomicBoolean()
        /** 关闭后旧句柄不能访问下一代。 */
        val value: T? get() = if (closed.get()) null else read()

        /** 重复关闭无副作用。 */
        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    /** 首次启动负责创建，后续同配置启动借用，冲突在访问目录之前抛出。 */
    fun acquire(key: K, create: () -> T): Lease<T> {
        while (true) {
            val candidate = Generation<K, T>(key) // 本次尝试的新代。
            val wait = synchronized(lock) {
                val active = current // 只在锁内读取当前代。
                if (active == null) {
                    current = candidate
                    null
                } else {
                    if (active.transition == null) {
                        check(active.key == key) { "指标采集会话配置冲突" }
                        return Lease({ active.value }) {}
                    }
                    active.transition
                }
            }
            if (wait != null) {
                wait.await()
                continue
            }
            try {
                candidate.value = create()
            } finally {
                synchronized(lock) {
                    if (candidate.value == null) current = null
                    candidate.transition?.countDown()
                    candidate.transition = null
                }
            }
            return Lease({ candidate.value }) { closeOwner(candidate) }
        }
    }

    /** 先使旧借用失效，再等待监听和队列退出，最后释放占用。 */
    private fun closeOwner(owner: Generation<K, T>) {
        val resource = synchronized(lock) {
            if (current !== owner) return
            owner.transition = CountDownLatch(1)
            owner.value.also { owner.value = null }
        }
        try {
            resource?.close()
        } finally {
            synchronized(lock) {
                current = null
                owner.transition?.countDown()
            }
        }
    }
}
