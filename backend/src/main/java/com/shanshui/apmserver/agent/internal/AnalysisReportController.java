package com.shanshui.apmserver.agent.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 应用成员按事件查看分析历史。 */
@RestController
public class AnalysisReportController {
    /** 只读历史服务。 */
    private final AnalysisReportService reports;

    /** 注入服务。 */
    public AnalysisReportController(AnalysisReportService reports) { this.reports = reports; }

    /** 禁止浏览器和代理缓存包含源码的报告。 */
    @GetMapping("/api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports")
    public ResponseEntity<List<AnalysisReportView>> list(@PathVariable UUID appId, @PathVariable String eventType, @PathVariable String eventId,
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size, Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.list(appId,eventType,eventId,authentication,page,size));
    }
}
