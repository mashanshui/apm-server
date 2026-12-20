package com.shanshui.performance.fps

import com.shanshui.performance.network.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

/** 快照与待发布项发生中断时，以磁盘状态决定可见性。 */
class SuspensionStoreTest {
    /** 测试独占目录。 */
    private val root = Files.createTempDirectory("segments").toFile()
    /** 注入失败的持久化步骤。 */
    private var failure = ""
    /** 可控 TTL。 */
    private var now = 18000L

    /** 只恢复磁盘原始元数据，不调用新运行的 FPS 构造器。 */
    private fun store(quota: Long = 1000000) = FpsEventStore(root, { error("新版本不应重建旧身份") },
        quota, 10000, clock = { now }, beforeStage = { if (failure == it) error(it) })

    /** 两帧各 600 ms，短段需要截断，延长后可完全保留。 */
    private fun save(store: FpsEventStore, id: String, revision: Long, ms: Long, final: Boolean) {
        val sample = SuspensionSnapshot(id, 1000, revision, ms * 1000000, 1200000000, 2)
        val event = FpsMetricEvent(2, id, "foreground_suspension_summary", 1000, "old-session", "old-process",
            "device", "test.app", "old-version", 1, "old-build", "prod", "official", "13", "phone",
            foregroundSuspensionSummary = SuspensionPayload(ms, sample.durationMs, 2))
        store.persistSuspension(sample, event, final)
    }

    /** 快照恢复保留 15 秒，不向退出时间外推。 */
    @Test fun restoresFrozenIdentityAndIsolatesDamage() {
        val store = store()
        save(store, "old", 1, 15000, false)
        File(root, "events/bad.snapshot").writeText("{")
        assertEquals(0, store.count())
        val next = store()
        next.restorePendingSession()
        val restored = next.peekBatch(3).single().record.event
        assertEquals("old-build", restored.buildId)
        assertEquals("old-session", restored.sessionId)
        assertEquals("old-version", restored.appVersion)
        assertEquals(15000L, restored.foregroundSuspensionSummary!!.foregroundDurationMs)
        assertEquals(1, File(root, "dead-letter").list()!!.size)
    }

    /** 只有真正封存时增加一次封顶诊断。 */
    @Test fun clampsOnlyOnSeal() {
        val store = store()
        save(store, "a", 1, 1000, false)
        assertEquals(0L, store.clippedSegments)
        save(store, "a", 2, 1500, true)
        save(store, "a", 1, 1000, false)
        assertEquals(1200L, store.peekBatch(1).single().record.event.foregroundSuspensionSummary!!.suspensionDurationMs)
        save(store, "b", 3, 1200, true)
        assertEquals(0L, store.clippedSegments)
        save(store, "c", 4, 1000, false)
        val recovered = store()
        repeat(2) { recovered.restorePendingSession() }
        assertEquals(1L, recovered.clippedSegments)
        assertEquals(1000L, recovered.peekBatch(3).last().record.event.foregroundSuspensionSummary!!.suspensionDurationMs)
    }

    /** 冻结、删除与发布的任一步中断都不影响无关事件。 */
    @Test fun retriesAllPublicationStages() {
        for (stage in listOf("write", "delete", "rename")) {
            val store = store()
            save(store, "ready", 1, 1500, true)
            save(store, "early", 2, 1000, false)
            failure = stage
            save(store, "early", 3, 1500, true)
            save(store, "later", 4, 2000, false)
            val readers = Executors.newFixedThreadPool(3)
            try {
                List(10) { readers.submit<String> { store.peekBatch(10).single().record.event.eventId } }
                    .forEach { assertEquals("ready", it.get()) }
            } finally { readers.shutdownNow() }
            failure = ""
            val retry = if (stage == "write") store else store()
            retry.retrySuspensions()
            assertTrue(File(root, "events/later.snapshot").isFile)
            assertEquals(1500L, retry.peekBatch(10).first { it.record.event.eventId == "early" }
                .record.event.foregroundSuspensionSummary!!.foregroundDurationMs)
            retry.restorePendingSession()
            assertEquals(3, retry.count())
            retry.acknowledge(listOf("ready", "early", "later"))
            retry.restorePendingSession()
            assertEquals(0, retry.count())
        }
    }

    /** 独立正式文件损坏时只隔离一次，保留其他编号。 */
    @Test fun isolatesStandaloneCorruptRecord() {
        val queue = store() // 正常记录和损坏文件共用目录。
        save(queue, "good", 1, 1500, true)
        val bad = File(root, "events/bad.json") // 没有同名快照和待发布文件。
        bad.writeText("{")
        repeat(2) { queue.restorePendingSession() }
        assertFalse(bad.exists())
        assertEquals(1, File(root, "dead-letter").list()!!.size)
        assertEquals("good", queue.peekBatch(2).single().record.event.eventId)
    }

    /** 正式文件优先，运行时清理同编号残留快照，不提前发布活跃段。 */
    @Test fun retriesSnapshotCleanup() {
        val queue = store() // 当前进程的队列。
        save(queue, "done", 1, 1500, true)
        save(queue, "active", 2, 1000, false)
        val stale = File(root, "events/done.snapshot") // 模拟上次清理失败。
        stale.writeText("stale")
        assertTrue(queue.peekBatch(2).isEmpty())
        queue.retrySuspensions()
        assertFalse(stale.exists())
        assertTrue(File(root, "events/active.snapshot").exists())
        assertEquals("done", queue.peekBatch(2).single().record.event.eventId)
    }

    /** 配额与过期都必须清除残留快照。 */
    @Test fun evictsLogicalEvent() {
        for (quota in listOf(1L, 1000000L)) {
            val store = store(quota)
            failure = "delete"
            save(store, "a", 1, 1000, false)
            save(store, "a", 2, 1500, true)
            if (quota > 1) {
                now += 10001
                store.expireOlderThan()
            }
            failure = ""
            val next = store()
            next.restorePendingSession()
            assertEquals(0, next.count())
        }
    }

    /** 每次测试只清理本次创建的临时目录。 */
    @org.junit.After fun clean() { root.deleteRecursively() }
}
