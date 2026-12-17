package com.shanshui.apmserver.anr.internal.persistence;

import com.shanshui.apmserver.anr.api.AnrEventSummary;
import com.shanshui.apmserver.anr.api.AnrIssues;
import com.shanshui.apmserver.anr.api.AnrTrend;
import com.shanshui.apmserver.anr.internal.domain.AnrCounts;
import com.shanshui.apmserver.anr.internal.domain.AnrEvent;
import com.shanshui.apmserver.anr.internal.domain.AnrGroup;
import com.shanshui.apmserver.anr.internal.domain.AnrQueryFilter;
import com.shanshui.apmserver.anr.internal.port.AnrRepository;
import com.shanshui.apmserver.anr.internal.port.AnrSymbolicationStore;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.platform.api.StorageProperties;
import com.shanshui.apmserver.telemetry.api.AppendResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** 测试和本地内存模式的不可变 ANR 存储。 */
@Repository
@ConditionalOnProperty(name = "apm.storage.mode", havingValue = "memory", matchIfMissing = true)
public class InMemoryAnrRepository implements AnrRepository {
    /** 应用和事件的独立键。 */
    private record Key(UUID appId, String eventId) { }
    /** 内存存储可用性。 */
    private final StorageProperties properties;
    /** 当前已发布的分区。 */
    private final AnrSymbolicationStore states;
    /** 首次确认的事件。 */
    private final Map<Key, AnrEvent> events = new ConcurrentHashMap<>();

    /** 共享测试存储配置。 */
    public InMemoryAnrRepository(StorageProperties properties,
            AnrSymbolicationStore states) {
        this.states = states;
        this.properties = properties;
    }

    /** 原子地保留首次事件。 */
    @Override
    public AppendResult append(AnrEvent event) {
        ensureAvailable();
        var key = new Key(event.metadata().appId(), event.metadata().eventId());
        return events.putIfAbsent(key, event) == null ? new AppendResult(1, 0) : new AppendResult(0, 1);
    }

    /** 按应用隔离读取。 */
    @Override
    public Optional<AnrEvent> find(UUID appId, String eventId) {
        ensureAvailable();
        return Optional.ofNullable(events.get(new Key(appId, eventId)));
    }

    /** 单次查询为每条事实只读取一次还原状态。 */
    private List<AnrEventSummary> selected(AnrQueryFilter filter) {
        ensureAvailable();
        return events.values().stream().filter(event -> matches(event, filter)).map(event -> {
            // 首次元数据及当前主线程归组。
            var m = event.metadata();
            // 只取当前 main 视图。
            var group = states.find(m.appId(), m.eventId(), "main").flatMap(view -> AnrGroup.restored(m.appId(), "main", view))
                    .orElse(event.baseGroup()).response();
            return new AnrEventSummary(m.eventId(), m.occurredAt(), m.appVersion(), m.versionCode(), m.deviceModel(),
                    event.payload().source(), Objects.toString(m.buildId(), ""), Objects.toString(m.osVersion(), ""),
                    m.anonymousDeviceId(), group);
        }).filter(row -> filter.fingerprint() == null || filter.fingerprint().equals(row.group().fingerprint())).toList();
    }

    /** 统计独立设备。 */
    private long devices(List<AnrEventSummary> rows) {
        return rows.stream().map(AnrEventSummary::anonymousDeviceId).distinct().count();
    }

    /** 按问题统计。 */
    @Override
    public AnrCounts overview(AnrQueryFilter filter) {
        // 单次查询的逻辑事件。
        var rows = selected(filter);
        return new AnrCounts(rows.size(), devices(rows), rows.stream().map(row -> row.group().fingerprint()).distinct().count());
    }

    /** 每个桶独立去重。 */
    @Override
    public List<AnrTrend.Point> trend(AnrQueryFilter filter) {
        return selected(filter).stream().collect(Collectors.groupingBy(row -> row.occurredAt().truncatedTo(filter.unit())))
                .entrySet().stream().map(entry -> new AnrTrend.Point(entry.getKey(), entry.getValue().size(), devices(entry.getValue()))).toList();
    }

    /** 内存模式的全量排序对照。 */
    @Override
    public AnrIssues issues(AnrQueryFilter filter, int page, String sortBy, boolean ascending) {
        // 同一批数据计算分母。
        var rows = selected(filter);
        // 唯一问题对应的事件集。
        var groups = rows.stream().collect(Collectors.groupingBy(row -> row.group().fingerprint()));
        // 指纹始终升序。
        Comparator<AnrIssues.Issue> metric = switch (sortBy) {
            case "eventCount" -> Comparator.comparingLong(AnrIssues.Issue::eventCount);
            case "affectedDeviceCount" -> Comparator.comparingLong(AnrIssues.Issue::affectedDeviceCount);
            default -> Comparator.comparing(AnrIssues.Issue::lastSeenAt);
        };
        return new AnrIssues(groups.size(), rows.size(), devices(rows), groups.values().stream().map(group -> {
            // 临时归组内构建一致。
            var row = group.stream().max(Comparator.comparing(AnrEventSummary::occurredAt)).orElseThrow();
            // 仅临时问题投影构建。
            boolean temp = row.group().status().equals("temporary");
            return new AnrIssues.Issue(row.group(), row.occurredAt(), group.size(), devices(group),
                    temp ? row.appVersion() : null, temp ? row.versionCode() : null, temp ? row.buildId() : null);
        }).sorted((ascending ? metric : metric.reversed()).thenComparing(issue -> issue.group().fingerprint()))
                .skip((page - 1L) * 20).limit(20).toList());
    }

    /** 返回按发生时间和 UTF-8 事件标识降序排列的有限摘要。 */
    @Override
    public List<AnrEventSummary> list(AnrQueryFilter filter) {
        return selected(filter).stream().filter(event -> afterCursor(event, filter))
                .sorted(Comparator.comparing(AnrEventSummary::occurredAt)
                        .thenComparing(AnrEventSummary::eventId, this::compareIds).reversed())
                .limit(filter.limit() + 1L).toList();
    }

    /** 按应用版本和保留期返回有限候选身份。 */
    @Override
    public List<String> candidateIds(UUID appId, String appVersion, Instant afterTime, String afterEventId, int limit) {
        ensureAvailable();
        return events.values().stream().filter(event -> event.metadata().appId().equals(appId)
                        && event.metadata().appVersion().equals(appVersion) && !event.metadata().occurredAt().isBefore(afterTime))
                .map(event -> event.metadata().eventId())
                .filter(id -> afterEventId == null || compareIds(id, afterEventId) > 0)
                .sorted(this::compareIds).limit(limit).toList();
    }

    /** 判断事件是否属于当前应用和半开时间范围。 */
    private boolean matches(AnrEvent event, AnrQueryFilter filter) {
        var metadata = event.metadata();
        return metadata.appId().equals(filter.appId()) && !metadata.occurredAt().isBefore(filter.from())
                && metadata.occurredAt().isBefore(filter.to())
                && (filter.appVersion() == null || filter.appVersion().equals(metadata.appVersion()))
                && (filter.osVersion() == null || filter.osVersion().equals(metadata.osVersion()))
                && (filter.deviceModel() == null || filter.deviceModel().equals(metadata.deviceModel()))
                && (filter.source() == null || filter.source().equals(event.payload().source()));
    }

    /** 用与数据库相同的排序元组判定下一页。 */
    private boolean afterCursor(AnrEventSummary event, AnrQueryFilter filter) {
        if (filter.afterTime() == null) return true;
        int time = event.occurredAt().compareTo(filter.afterTime());
        return time < 0 || time == 0 && compareIds(event.eventId(), filter.afterId()) < 0;
    }

    /** ClickHouse String 按 UTF-8 字节排序。 */
    private int compareIds(String left, String right) {
        return Arrays.compareUnsigned(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    /** 在测试环境明确清理隔离数据。 */
    public void clear() {
        events.clear();
    }

    /** 存储不可用时不得确认写入。 */
    private void ensureAvailable() {
        if (!properties.isInMemoryAvailable()) throw new EventStoreUnavailableException();
    }
}
