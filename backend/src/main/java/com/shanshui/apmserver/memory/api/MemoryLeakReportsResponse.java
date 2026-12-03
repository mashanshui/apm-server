package com.shanshui.apmserver.memory.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 当前筛选范围内的问题报告分页。
 * @param appId 应用标识
 * @param from 开始时间（含）
 * @param to 结束时间（不含）
 * @param total 匹配报告总数
 * @param page 当前页码
 * @param pageSize 页面大小
 * @param items 当前页报告
 * @param status 数据状态
 * @param dataSource 数据来源
 */
public record MemoryLeakReportsResponse(UUID appId, Instant from, Instant to, long total, int page, int pageSize,
                                        List<MemoryLeakReportItem> items, String status, String dataSource) {
}
