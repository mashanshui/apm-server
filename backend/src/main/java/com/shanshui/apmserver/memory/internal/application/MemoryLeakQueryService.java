package com.shanshui.apmserver.memory.internal.application;

import com.shanshui.apmserver.memory.api.*;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakQueryFilter;
import com.shanshui.apmserver.memory.internal.port.MemoryLeakReportRepository;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

/** 生产只接收聚合页和有界趋势桶，不加载全部报告正文。 */
@Service
public class MemoryLeakQueryService {
    /** 查询流程日志，不记录报告正文或筛选值。 */
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(MemoryLeakQueryService.class);
    /** 事实查询适配器负责数据库聚合。 */
    private final MemoryLeakReportRepository repository;
    /** 注入事实查询端口。 */
    public MemoryLeakQueryService(MemoryLeakReportRepository repository) { this.repository = repository; }
    /** 页码偏移由仓储按 long 处理，全范围分母与当前页一次返回。 */
    public MemoryLeakIssuesResponse issues(MemoryLeakQueryFilter filter,int page,int pageSize,String sort,String order) {
        return repository.issues(filter,page,pageSize,sort,order);
    }
    /** 查询当前应用下的报告页，支持可选路径筛选。 */
    public MemoryLeakReportsResponse reports(MemoryLeakQueryFilter filter, int page, int pageSize) {
        return reports(filter, page, pageSize, false);
    }

    /** 由查询入口指定是否仅匹配组件泄漏，签名筛选本身不决定范围。 */
    public MemoryLeakReportsResponse reports(MemoryLeakQueryFilter filter, int page, int pageSize, boolean issuesOnly) {
        // 仓储只返回当前页及全范围计数。
        MemoryLeakReportsResponse response = repository.reports(filter, page, pageSize, issuesOnly);
        LOGGER.debug("内存泄漏报告分页查询完成，应用={}，仅问题={}，页码={}，总数={}", filter.appId(), issuesOnly, page, response.total());
        return response;
    }
    /** 精确读取当前应用报告，仅映射公开字段。 */
    public MemoryLeakReportDetailResponse report(UUID appId, UUID eventId) {
        // 存储查询同时限定应用与事件，避免跨应用泄露。
        var value = repository.detail(appId, eventId).orElseThrow(() -> {
            LOGGER.debug("内存泄漏报告不存在，应用={}，事件={}", appId, eventId);
            return new com.shanshui.apmserver.platform.api.QueryValidationException("EVENT_NOT_FOUND", "内存泄漏报告不存在", 404);
        });
        // 从领域路径中移除内部内容哈希。
        List<MemoryLeakReportPath> paths = value.paths().stream().map(path -> new MemoryLeakReportPath(
                path.signature(), path.gcRoot(), path.leakReason(), path.instanceCount(), path.path())).toList();
        LOGGER.debug("内存泄漏报告详情查询完成，应用={}，事件={}，引用链数={}", appId, eventId, paths.size());
        return new MemoryLeakReportDetailResponse(value.eventId(), value.occurredAt(), value.receivedAt(),
                value.packageName(), value.appVersion(), value.versionCode(), value.anonymousDeviceId(),
                value.processName(), value.sessionId(), value.processId(), value.buildId(), value.environment(), value.channel(),
                value.deviceModel(), value.scene(), value.manufacturer(), value.sdkInt(), value.dumpReason(), paths, value.report());
    }
    /** 在任何仓储访问前拒绝超过 2000 桶的范围，仅在内存补齐有界空桶。 */
    public MemoryLeakTrendResponse trend(MemoryLeakQueryFilter filter,String interval) {
        long seconds = switch(interval) { case "5m" -> 300; case "hour" -> 3600; case "day" -> 86400;
            default -> throw new MemoryLeakReportValidationException("interval 不受支持"); };
        Instant first = Instant.ofEpochSecond(Math.floorDiv(filter.from().getEpochSecond(),seconds)*seconds);
        Duration span = Duration.between(first,filter.to());
        long count = Math.floorDiv(span.getSeconds(),seconds) + (span.getSeconds()%seconds != 0 || span.getNano()!=0 ? 1 : 0);
        if (count > 2000) throw new MemoryLeakReportValidationException("趋势桶数量超过 2000");
        List<MemoryLeakTrendPoint> nonempty = repository.trend(filter,seconds);
        Map<Instant,MemoryLeakTrendPoint> indexed = new HashMap<>();
        nonempty.forEach(point -> indexed.put(point.bucketStart(),point));
        List<MemoryLeakTrendPoint> points = new ArrayList<>();
        for (Instant bucket=first;bucket.isBefore(filter.to());bucket=bucket.plusSeconds(seconds)) {
            points.add(indexed.getOrDefault(bucket,new MemoryLeakTrendPoint(bucket,0,0)));
        }
        return new MemoryLeakTrendResponse(filter.appId(),filter.from(),filter.to(),interval,List.copyOf(points),
                nonempty.isEmpty()?"no_data":"ok",repository.dataSource());
    }
}
