package com.shanshui.apmserver.agent.internal;

import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 分析关闭后仍按原保留期清理主报告与挂接修复记录正文。 */
@Service
public class AnalysisMaintenance {
    /** PostgreSQL 单语句执行有界清理。 */
    private final JdbcTemplate jdbc;

    /** 注入管理数据库。 */
    public AnalysisMaintenance(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 并行实例跳过已锁行，单批主报告与修复记录各最多清理一百份。 */
    @Scheduled(fixedDelayString="${apm.agent.analysis.maintenance-interval-ms:10000}", initialDelayString="${apm.agent.analysis.maintenance-initial-delay-ms:60000}")
    public void sweep() {
        // 保留摘要和归属用于幂等重传。
        int reportCount = jdbc.update("""
            UPDATE crash_analysis_report SET content_expired=true,result=NULL,result_text=NULL
            WHERE report_id IN (SELECT report_id FROM crash_analysis_report
                WHERE NOT content_expired AND created_at < now()-interval '30 days'
                ORDER BY created_at,report_id LIMIT 100 FOR UPDATE SKIP LOCKED)
            """);
        if (reportCount > 0) LoggerFactory.getLogger(getClass()).info("清理过期分析正文 {} 份", reportCount);
        // 同步清理超过 30 天的挂接修复记录正文，保留元数据与状态。
        int repairCount = jdbc.update("""
            UPDATE crash_analysis_report_repair SET content_expired=true,result=NULL,result_text=NULL
            WHERE repair_id IN (SELECT repair_id FROM crash_analysis_report_repair
                WHERE NOT content_expired AND created_at < now()-interval '30 days'
                ORDER BY created_at,repair_id LIMIT 100 FOR UPDATE SKIP LOCKED)
            """);
        if (repairCount > 0) LoggerFactory.getLogger(getClass()).info("清理过期分析修复正文 {} 份", repairCount);
    }
}
