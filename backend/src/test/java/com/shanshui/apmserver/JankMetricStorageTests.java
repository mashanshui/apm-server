package com.shanshui.apmserver;

import com.shanshui.apmserver.bootstrap.internal.observability.MicrometerTelemetryMetrics;
import com.shanshui.apmserver.ingest.api.*;
import com.shanshui.apmserver.jank.api.*;
import com.shanshui.apmserver.jank.internal.domain.MetricQueryFilter;
import com.shanshui.apmserver.jank.internal.persistence.*;
import com.shanshui.apmserver.jank.internal.port.*;
import com.shanshui.apmserver.platform.api.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 使用独立随机应用；真实库仅在显式提供隔离环境地址时运行。 */
class JankMetricStorageTests {
    /** 测试应用。 */
    private final UUID app = UUID.randomUUID();
    /** 统一发生时间。 */
    private final long now = System.currentTimeMillis() - 1000;
    /** 写入端口。 */
    private JankEventRepository events;
    /** 查询端口。 */
    private JankMetricsRepository metrics;
    /** 计数客户端。 */
    private CountingClient client;

    /** 以真实客户端执行 SQL，并支持在指定写入前注入故障。 */
    private static class CountingClient extends ClickHouseHttpClient {
        /** 各表读取次数。 */
        final AtomicInteger reads = new AtomicInteger();
        /** 实际尝试的写入。 */
        final List<String> writes = new CopyOnWriteArrayList<>();
        /** 故障表名。 */
        volatile String fail;
        /** 拒绝不完整读取。 */
        volatile boolean failRead;

        /** 绑定隔离环境。 */
        CountingClient(ClickHouseProperties properties) { super(properties); }

        /** 记录每块读取次数。 */
        @Override
        public String executeQuery(String sql, QueryBudget budget) {
            reads.incrementAndGet();
            if (failRead) throw new QueryValidationException("QUERY_RESOURCE_LIMIT", "扫描超限", 422);
            return super.executeQuery(sql, budget);
        }

        /** 模拟原始记录成功、专用表失败。 */
        @Override
        public String execute(String sql, String body) {
            writes.add(sql);
            if (fail != null && sql.contains(fail)) throw new EventStoreUnavailableException();
            return super.execute(sql, body);
        }
    }

    /** 使用同一组业务断言覆盖两种存储。 */
    private void setup(boolean live) {
        if (!live) {
            events = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
            metrics = new InMemoryJankMetricsRepository(events);
            return;
        }
        // 只使用显式指定的本机隔离实例。
        String url = System.getenv("APM_TEST_METRIC_URL");
        assumeTrue(url != null && url.matches("http://127[.]0[.]0[.]1:[0-9]+"));
        // 隔离容器使用默认匿名账户。
        var config = new ClickHouseProperties();
        config.setUrl(url);
        config.setUsername("default");
        client = new CountingClient(config);
        events = new ClickHouseJankEventRepository(client, CrashTestSupport.objectMapper(),
                new MicrometerTelemetryMetrics(new SimpleMeterRegistry()));
        metrics = new ClickHouseJankMetricsRepository(client, CrashTestSupport.objectMapper());
    }

    /** 负值选择 FPS，否则生成挂起。 */
    private EventEnvelope sample(String id, long time, String device, long duration) {
        return new EventEnvelope(2, id, duration < 0 ? "frame_scene_summary" : "foreground_suspension_summary",
                time, "session", CrashTestSupport.PROCESS_ID, device, "com.example.app", "1", 1, "build",
                "prod", "official", "16", "Pixel", "wifi", null, null, null, null,
                duration < 0 ? new FrameSceneSummaryPayload("screen", "fps-v1", 1000L, 40, 60.0, -1.0 * duration, Map.of()) : null,
                duration < 0 ? null : new ForegroundSuspensionSummaryPayload(id.startsWith("old") ? "suspension-v1" : "frame-metrics-v1",
                        id.equals("quiet") ? 1200000L : 600000L, duration, duration == 0 ? 0 : 1, 200L));
    }

    /** 固定时间窗与独立点数上限。 */
    private MetricQueryFilter filter(long from, long to, int limit, String algorithm) {
        return new MetricQueryFilter(app, Instant.ofEpochMilli(from), Instant.ofEpochMilli(to),
                null, null, null, null, null, null, algorithm, limit, 5000);
    }

    /** 通过批次分派验证重复、冲突与设备日。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void mergesAfterDeduplication(boolean live) {
        setup(live);
        // 同日同设备两条，另一设备一条。
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties());
        var first = sample("one", now, "a", 3500);
        var batch = CrashTestSupport.batch(List.of(first, first, sample("quiet", now, "a", 0),
                sample("second", now, "b", 0), sample("old", now, "a", 500), sample("fps", now, "a", -40)));
        assertEquals(5, ingest.ingest(app, batch).accepted());
        assertEquals(6, ingest.ingest(app, batch).duplicate());
        // 不允许跨类型、时间、设备和数值重用。
        var conflict = ingest.ingest(app, CrashTestSupport.batch(List.of(sample("one", now, "a", -40),
                sample("one", now + 1, "a", 3500), sample("one", now, "b", 3500), sample("one", now, "a", 500),
                sample("fps", now, "a", -50), first)));
        assertEquals(5, conflict.rejected());
        assertEquals(1, conflict.duplicate());
        assertTrue(conflict.errors().stream().allMatch(e -> "EVENT_ID_CONFLICT".equals(e.code())));
        // 不同应用不共享去重范围。
        assertEquals(5, ingest.ingest(UUID.randomUUID(), batch).accepted());
        var query = filter(now - 1000, now + 1000, 50, null);
        var summary = metrics.querySuspension(query);
        assertEquals(2, summary.size());
        assertEquals(3, summary.getFirst().totalRecords());
        assertEquals(2, summary.getFirst().validDeviceDayRecords());
        assertEquals(3.5, summary.getFirst().averageSecondsPerHour());
        assertEquals(0.0, summary.getFirst().p50SecondsPerHour());
        assertEquals(2, metrics.querySuspensionTrend(query).size());
        assertEquals(2, metrics.queryDimensions(query, "suspension_rate", "deviceModel").size());
        assertEquals(1, metrics.queryFps(query).getFirst().totalRecords());
    }

    /** 对偶数个设备日按最邻近秩取值，三个查询必须一致，零值参与排序。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void comparesExactRanks(boolean live) {
        setup(live);
        // 第 50、90、99 个样本的挂起时长分别为 49、89、98 秒。
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties());
        var samples = new ArrayList<EventEnvelope>(); // 每台设备覆盖 600 秒。
        for (int i = 0; i < 100; i++) samples.add(sample("rank" + i, now, "device" + i, i * 1000L));
        assertEquals(100, ingest.ingest(app, CrashTestSupport.batch(samples)).accepted());
        // 每 1000 毫秒挂起对应 6 秒/小时。
        var expected = List.of(294.0, 534.0, 588.0);
        var query = filter(now - 1, now + 1, 50, null); // 只取本次固定时间。
        var summary = metrics.querySuspension(query).getFirst(); // 汇总。
        var trend = metrics.querySuspensionTrend(query).getFirst(); // UTC 日期。
        var model = metrics.queryDimensions(query, "suspension_rate", "deviceModel").getFirst(); // 单机型。
        assertEquals(expected, List.of(summary.p50SecondsPerHour(), summary.p90SecondsPerHour(), summary.p99SecondsPerHour()));
        assertEquals(expected, List.of(trend.p50(), trend.p90(), trend.p99()));
        assertEquals(expected, List.of(model.p50SecondsPerHour(), model.p90SecondsPerHour(), model.p99SecondsPerHour()));
    }

    /** 构造与指标编号碰撞的解析后个例。 */
    private com.shanshui.apmserver.jank.internal.domain.JankEvent artifact(String id) {
        // 单条主线程堆栈。
        var frame = new com.shanshui.apmserver.telemetry.api.StackFrame("com.example.App", "run", null, null, true);
        // 与线上解析入口共用存储模型。
        var envelope = new EventEnvelope(1, id, "jank", now, "session", CrashTestSupport.PROCESS_ID,
                "device", "com.example.app", "1", 1, "build", "prod", "official", "16", "Pixel", "wifi",
                Map.of(), Map.of(), null, new JankPayload("scene", "jank-v1", 200_000_000L, 100_000_000L,
                100_000_000L, List.of(new JankSample(0L, "stack")), Map.of("stack", List.of(frame)), 1, 1, 0), null, null);
        return JankTestSupport.storedEvent(app, envelope);
    }

    /** 检查双向类型冲突、正常重复确认及冲突时无补写。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void blocksCrossTypeRepair(boolean live) {
        setup(live);
        // 先写两个指标。
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties());
        var writer = new com.shanshui.apmserver.jank.internal.application.JankWriteCoordinator(events);
        assertEquals(2, ingest.ingest(app, CrashTestSupport.batch(List.of(
                sample("fps", now, "a", -40), sample("render", now, "a", 500)))).accepted());
        if (live) client.writes.clear();
        for (String id : List.of("fps", "render")) {
            // 反向提交不能生成任何个例明细。
            var conflict = assertThrows(InvalidStackArtifactException.class, () -> writer.append(app, List.of(artifact(id))));
            assertEquals("EVENT_ID_CONFLICT", conflict.getCode());
        }
        if (live) assertTrue(client.writes.isEmpty());
        var original = artifact("artifact"); // 已有卡顿个例。
        assertEquals(1, writer.append(app, List.of(original)).accepted());
        assertEquals(1, writer.append(app, List.of(original)).duplicate());
        var rejected = ingest.ingest(app, CrashTestSupport.batch(List.of(
                sample("artifact", now, "a", -40), sample("artifact", now, "a", 500))));
        assertEquals(2, rejected.rejected());
        assertTrue(rejected.errors().stream().allMatch(e -> "EVENT_ID_CONFLICT".equals(e.code())));
    }

    /** 原始字段按落库类型及键值比较。 */
    private EventEnvelope withFields(Number value, String label) {
        var source = sample("fields", now, "a", 500); // 专用载荷保持不变。
        return new EventEnvelope(2, source.eventId(), source.eventType(), now, "session", CrashTestSupport.PROCESS_ID,
                "a", "com.example.app", "1", 1, "build", "prod", "official", "16", "Pixel", "wifi",
                Map.of("value", value), Map.of("label", label), null, null, null, source.foregroundSuspensionSummary());
    }

    /** 同批及跨批次均检查可恢复的原始字段。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void comparesRawMaps(boolean live) {
        setup(live);
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties()); // 生产分派入口。
        var batch = CrashTestSupport.batch(List.of(withFields(1, "a"), withFields(1.0, "a"),
                withFields(2, "a"), withFields(1, "b"))); // 等价数值、测量冲突、属性冲突。
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = ingest.ingest(app, batch); // 首次写入后重新读取存储事实。
            assertEquals(1 - attempt, result.accepted());
            assertEquals(1 + attempt, result.duplicate());
            assertEquals(2, result.rejected());
            assertTrue(result.errors().stream().allMatch(e -> "EVENT_ID_CONFLICT".equals(e.code())));
        }
    }

    /** 缺少专用记录时仍须先匹配已落库的扩展字段。 */
    @Test
    void rejectsChangedMapsBeforeRepair() {
        setup(true);
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties()); // 批处理入口。
        var original = CrashTestSupport.batch(List.of(withFields(1, "a"))); // 只写入原始记录。
        client.fail = "apm_device_suspension_segment";
        assertThrows(EventStoreUnavailableException.class, () -> ingest.ingest(app, original));
        client.fail = null;
        client.writes.clear();
        assertEquals(2, ingest.ingest(app, CrashTestSupport.batch(List.of(withFields(2, "a"), withFields(1, "b")))).rejected());
        assertTrue(client.writes.isEmpty());
        assertEquals(1, ingest.ingest(app, original).duplicate());
        assertEquals(1, client.writes.size());
    }

    /** 读取失败不补写，原始记录匹配后允许按未保存的专用值补齐一次。 */
    @Test
    void repairsBothDetails() {
        setup(true);
        // 在第一张专用表写入前失败。
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties());
        var batch = CrashTestSupport.batch(List.of(sample("fps", now, "a", -40), sample("one", now, "a", 3500)));
        client.fail = "apm_frame_scene_summary";
        assertThrows(EventStoreUnavailableException.class, () -> ingest.ingest(app, batch));
        client.fail = null;
        client.writes.clear();
        client.failRead = true;
        assertThrows(EventStoreUnavailableException.class, () -> ingest.ingest(app, batch));
        client.failRead = false;
        assertEquals(1, ingest.ingest(app, CrashTestSupport.batch(List.of(sample("one", now, "b", 3500)))).rejected());
        assertTrue(client.writes.isEmpty());
        // 首个身份一致的有效重试补齐，后续不同数值成为冲突。
        var repair = ingest.ingest(app, CrashTestSupport.batch(List.of(sample("one", now, "a", 500),
                sample("one", now, "a", 3500), sample("fps", now, "a", -40))));
        assertEquals(2, repair.duplicate());
        assertEquals(1, repair.rejected());
        assertEquals(2, client.writes.size());
        assertEquals(1, ingest.ingest(app, batch).rejected());
        assertEquals(2, client.writes.size());
    }

    /** 同步发出两份请求，超时视为死锁。 */
    private List<BatchIngestResponse> race(UUID other, List<EventEnvelope> left, List<EventEnvelope> right) throws Exception {
        // 使用独立入口模拟两个请求线程。
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties());
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            // 屏障之后才开始写入。
            var first = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return ingest.ingest(app, CrashTestSupport.batch(left));
            });
            // 第二组可逆序持有相同 ID。
            var second = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return ingest.ingest(other, CrashTestSupport.batch(right));
            });
            return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
    }

    /** 两种存储下的并发同 ID、冲突、逆序多 ID 和跨应用。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void serializesWriters(boolean live) throws Exception {
        setup(live);
        for (int i = 0; i < 5; i++) {
            // 独立编号分别制造等价、类型、设备、时间、载荷冲突。
            String id = "race" + i;
            var event = sample(id, now, "a", 500);
            var other = sample(id, i == 3 ? now + 1 : now, i == 2 ? "b" : "a", i == 1 ? -40 : i == 4 ? 600 : 500);
            var results = race(app, List.of(event), List.of(other));
            assertEquals(1, results.stream().mapToInt(BatchIngestResponse::accepted).sum());
            assertEquals(i == 0 ? 1 : 0, results.stream().mapToInt(BatchIngestResponse::duplicate).sum());
            assertEquals(i == 0 ? 0 : 1, results.stream().mapToInt(BatchIngestResponse::rejected).sum());
            assertTrue(results.stream().flatMap(r -> r.errors().stream()).allMatch(e -> "EVENT_ID_CONFLICT".equals(e.code())));
        }
        // 逆序写入不能交错胜出。
        var pair = List.of(sample("x", now, "a", 0), sample("y", now, "a", 500));
        assertEquals(2, race(app, pair, pair.reversed()).stream().mapToInt(BatchIngestResponse::duplicate).sum());
        assertEquals(2, race(UUID.randomUUID(), pair, pair).stream().mapToInt(BatchIngestResponse::accepted).sum());
        // 统计只包含七条胜出记录。
        var query = filter(now - 1, now + 2, 50, null);
        assertEquals(7, metrics.querySuspension(query).getFirst().totalRecords()
                + metrics.queryFps(query).stream().mapToLong(FpsMetricAggregate::totalRecords).sum());
        if (live) {
            // 原始表已写入，两个并发重试只允许一次补写。
            var missing = List.of(sample("repair", now, "a", 500));
            client.fail = "apm_device_suspension_segment";
            assertThrows(EventStoreUnavailableException.class, () -> CrashTestSupport.ingestion(events,
                    CrashTestSupport.ingestProperties()).ingest(app, CrashTestSupport.batch(missing)));
            client.fail = null;
            client.writes.clear();
            assertEquals(2, race(app, missing, missing).stream().mapToInt(BatchIngestResponse::duplicate).sum());
            assertEquals(1, client.writes.size());
            assertEquals("8", client.execute("SELECT count() FROM apm_event_raw WHERE app_id='" + app + "'").trim());
        }
    }

    /** 持锁请求阻塞时，竞争者超时释放；原请求失败后可以重新写入。 */
    @Test
    void releasesLocksOnTimeoutAndFailure() throws Exception {
        // 精确控制进入存储和退出时机。
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var repo = new InMemoryJankEventRepository(CrashTestSupport.storageProperties()) {
            /** 首次写入阻塞并失败。 */
            @Override
            public List<Outcome> appendMetrics(UUID id, List<com.shanshui.apmserver.jank.internal.domain.JankStoredSignal> batch) {
                if (entered.getCount() == 0) return super.appendMetrics(id, batch);
                entered.countDown();
                try {
                    release.await(6, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new EventStoreUnavailableException();
            }
        };
        // 按相反顺序竞争同一组锁。
        var ingest = CrashTestSupport.ingestion(repo, CrashTestSupport.ingestProperties());
        var pair = List.of(sample("x", now, "a", 0), sample("y", now, "a", 500));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var writer = pool.submit(() -> ingest.ingest(app, CrashTestSupport.batch(pair)));
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(EventStoreUnavailableException.class, () -> ingest.ingest(app, CrashTestSupport.batch(pair.reversed())));
            } finally {
                release.countDown();
            }
            assertInstanceOf(EventStoreUnavailableException.class, assertThrows(ExecutionException.class, writer::get).getCause());
            assertEquals(2, ingest.ingest(app, CrashTestSupport.batch(pair)).accepted());
        }
    }

    /** 批次分块与重复项不放大 SQL 次数。 */
    @Test
    void boundsStatementCounts() {
        setup(true);
        var ingest = CrashTestSupport.ingestion(events, CrashTestSupport.ingestProperties());
        for (int size : new int[]{1, 100, 101}) {
            // 为每种规模使用独立的事件编号。
            var batch = new ArrayList<EventEnvelope>();
            for (int i = 0; i < size; i++) batch.add(sample(size + "-" + i, now, "a", i % 2 == 0 ? 500 : -40));
            batch.add(batch.getFirst());
            client.reads.set(0);
            client.writes.clear();
            assertEquals(size, ingest.ingest(app, CrashTestSupport.batch(batch)).accepted());
            assertEquals(size > 100 ? 6 : 3, client.reads.get());
            assertEquals(size == 1 ? 2 : size == 100 ? 3 : 5, client.writes.size());
            client.writes.clear();
            assertEquals(size + 1, ingest.ingest(app, CrashTestSupport.batch(batch)).duplicate());
            assertTrue(client.writes.isEmpty());
            assertEquals(size > 100 ? 12 : 6, client.reads.get());
        }
    }

    /** 先按完整区间聚合，再对算法日点限量。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void limitsOnlyAggregatedPoints(boolean live) {
        setup(live);
        // 构造 32 个 UTC 日期，首尾边界有窗外数据。
        long day = 86400000L;
        long start = Instant.ofEpochMilli(now).truncatedTo(ChronoUnit.DAYS).toEpochMilli() - 33 * day;
        var batch = new ArrayList<EventEnvelope>();
        for (int i = 0; i < 32; i++) {
            // 末日样本落在正午之前。
            long time = start + i * day + (i == 31 ? 1 : day / 2);
            batch.add(sample("old" + i, time, "a", 500));
            batch.add(sample("new" + i, time, "a", 500));
        }
        batch.add(sample("early", start, "a", 0));
        batch.add(sample("late", start + 31 * day + day / 2, "a", 0));
        var config = CrashTestSupport.ingestProperties();
        config.setMaxPastDays(40);
        assertEquals(66, CrashTestSupport.ingestion(events, config).ingest(app, CrashTestSupport.batch(batch)).accepted());
        var full = metrics.querySuspensionTrend(filter(start, start + 31 * day, 500, null));
        assertEquals(62, full.size());
        assertEquals(2, full.getFirst().totalRecords());
        assertEquals(1.5, full.getFirst().average());
        assertEquals(full.subList(0, 1), metrics.querySuspensionTrend(filter(start, start + 31 * day, 1, null)));
        assertEquals(31, metrics.querySuspensionTrend(filter(start, start + 31 * day, 500, "suspension-v1")).size());
        var shifted = metrics.querySuspensionTrend(filter(start + day / 2, start + 31 * day + day / 2, 500, null));
        assertEquals(64, shifted.size());
        assertTrue(shifted.stream().allMatch(point -> point.totalRecords() == 1));
        assertEquals(Instant.ofEpochMilli(start + day * 31), shifted.getLast().bucketStart());
    }
}
