package com.shanshui.apmserver.memory.internal.persistence;

import com.shanshui.apmserver.memory.internal.domain.MemoryDimensions;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakReport;
import com.shanshui.apmserver.memory.api.MemoryLeakReportItem;
import com.shanshui.apmserver.memory.api.MemoryLeakReportsResponse;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakQueryFilter;
import com.shanshui.apmserver.memory.internal.port.MemoryLeakReportRepository;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.platform.api.StorageProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 内存验证适配器，按应用和事件 UUID 保存完整报告事实。 */
@Repository
@ConditionalOnProperty(name = "apm.storage.mode", havingValue = "memory", matchIfMissing = true)
public class InMemoryMemoryLeakReportRepository implements MemoryLeakReportRepository {
    private final Map<String, MemoryLeakReport> reports = new ConcurrentHashMap<>();
    private volatile boolean available;
    public InMemoryMemoryLeakReportRepository(StorageProperties properties) { available = properties.isInMemoryAvailable(); }
    @Override public synchronized void append(MemoryLeakReport report) { ensure(); reports.putIfAbsent(key(report.appId(), report.eventId()), report); }
    @Override public Optional<MemoryLeakReport> findByEventId(UUID appId, UUID eventId) { ensure(); return Optional.ofNullable(reports.get(key(appId, eventId))); }
    @Override public List<MemoryLeakReport> findAll(MemoryLeakQueryFilter filter) {
        ensure(); List<MemoryLeakReport> result = new ArrayList<>();
        for (MemoryLeakReport report : reports.values()) {
            if (!report.appId().equals(filter.appId()) || report.occurredAt().isBefore(filter.from()) || !report.occurredAt().isBefore(filter.to())) continue;
            if (!matches(filter.appVersion(), MemoryDimensions.normalized(report.appVersion())) || !matches(filter.deviceModel(), MemoryDimensions.normalized(report.deviceModel())) ||
                    !matches(filter.processName(), MemoryDimensions.normalized(report.processName())) || !matches(filter.scene(), report.scene()) ||
                    !matches(filter.manufacturer(), report.manufacturer()) || (filter.sdkInt() != null && !filter.sdkInt().equals(report.sdkInt())) ||
                    !matches(filter.dumpReason(), report.dumpReason()) || !matches(filter.anonymousDeviceId(), report.anonymousDeviceId())) continue;
            if (filter.signature() != null && report.paths().stream().noneMatch(p -> filter.signature().equals(p.signature()))) continue;
            if (filter.keyword() != null && report.paths().stream().noneMatch(p -> keyword(filter.keyword(), p))) continue;
            result.add(report);
        }
        result.sort(Comparator.comparing(MemoryLeakReport::occurredAt).thenComparing(MemoryLeakReport::eventId));
        return List.copyOf(result);
    }
    /** 内存模式使用确定性参考实现，不作为生产大数据查询。 */
    @Override public com.shanshui.apmserver.memory.api.MemoryLeakIssuesResponse issues(MemoryLeakQueryFilter filter,int page,int size,String sort,String order) {
        return new com.shanshui.apmserver.memory.internal.application.MemoryLeakReferenceQueries(findAll(filter)).issues(filter,page,size,sort,order);
    }
    /** 仅在内存验证模式计算报告页，并在同一条路径上同时匹配签名与关键词。 */
    @Override public MemoryLeakReportsResponse reports(MemoryLeakQueryFilter filter, int page, int size, boolean issuesOnly) {
        // 无路径筛选时保留空引用链报告；有筛选时要求同一条路径同时匹配。
        List<MemoryLeakReport> matched = findAll(filter).stream()
                .filter(report -> (!issuesOnly && filter.signature() == null && filter.keyword() == null)
                        || report.paths().stream().anyMatch(path ->
                        (!issuesOnly || path.tracksIssue())
                                && (filter.signature() == null || filter.signature().equals(path.signature()))
                                && (filter.keyword() == null || keyword(filter.keyword(), path))))
                .sorted(Comparator.comparing(MemoryLeakReport::occurredAt).reversed()
                        .thenComparing(InMemoryMemoryLeakReportRepository::compareEventIds))
                .toList();
        // 超过末页时偏移收敛到集合末尾。
        int start = (int) Math.min((long) (page - 1) * size, matched.size());
        // 结束位置不得超过实际记录数。
        int end = (int) Math.min((long) start + size, matched.size());
        // 响应仅包含公开的报告标量。
        List<MemoryLeakReportItem> items = matched.subList(start, end).stream().map(report ->
                new MemoryLeakReportItem(report.eventId(), report.occurredAt(), report.appVersion(), report.versionCode(),
                        report.deviceModel(), report.manufacturer(), report.sdkInt(), report.scene(), report.dumpReason(),
                        report.processName(), report.anonymousDeviceId())).toList();
        return new MemoryLeakReportsResponse(filter.appId(), filter.from(), filter.to(), matched.size(), page, size,
                items, matched.isEmpty() ? "no_data" : "ok", dataSource());
    }
    /** ClickHouse 的 UUID 原生升序先比较低 64 位，再比较高 64 位，均按无符号值处理。 */
    private static int compareEventIds(MemoryLeakReport left, MemoryLeakReport right) {
        // 保持参考仓储与数据库在相同时间的分页顺序一致。
        int low = Long.compareUnsigned(left.eventId().getLeastSignificantBits(), right.eventId().getLeastSignificantBits());
        return low != 0 ? low : Long.compareUnsigned(left.eventId().getMostSignificantBits(), right.eventId().getMostSignificantBits());
    }
    /** 参考实现只返回非空桶，空桶由服务统一补齐。 */
    @Override public List<com.shanshui.apmserver.memory.api.MemoryLeakTrendPoint> trend(MemoryLeakQueryFilter filter,long seconds) {
        return new com.shanshui.apmserver.memory.internal.application.MemoryLeakReferenceQueries(findAll(filter))
                .trend(filter,seconds==300?"5m":seconds==3600?"hour":"day").points().stream()
                .filter(point -> point.occurrenceCount()>0).toList();
    }
    @Override public String dataSource() { return "memory"; }
    @Override public Set<String> findAttachmentPaths() {
        ensure();
        return reports.values().stream().map(MemoryLeakReport::attachmentPath)
                .filter(path -> path != null && !path.isBlank()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
    public void setAvailable(boolean value) { available = value; }
    public void clear() { reports.clear(); }
    private boolean matches(String expected, String actual) { return expected == null || expected.equals(actual); }
    private boolean keyword(String value, com.shanshui.apmserver.memory.internal.domain.MemoryLeakPath path) {
        if (path.signature().contains(value) || path.leakReason().contains(value) || path.gcRoot().contains(value)) return true;
        return path.path().stream().anyMatch(n -> n.reference().contains(value) || n.referenceType().contains(value) || (n.declaredClass() != null && n.declaredClass().contains(value)));
    }
    private String key(UUID appId, UUID eventId) { return appId + "\u0000" + eventId; }
    private void ensure() { if (!available) throw new EventStoreUnavailableException(); }
}
