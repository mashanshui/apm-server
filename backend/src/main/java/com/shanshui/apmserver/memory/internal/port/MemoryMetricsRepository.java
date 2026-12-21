package com.shanshui.apmserver.memory.internal.port;

import com.shanshui.apmserver.memory.api.MemoryRunsResponse;
import com.shanshui.apmserver.memory.api.MemoryMetricStats;
import com.shanshui.apmserver.memory.internal.domain.MemoryQueryFilter;
import com.shanshui.apmserver.memory.internal.domain.MemoryTrendAggregate;

import java.util.List;

/** 内存概览和趋势统计端口。 */
public interface MemoryMetricsRepository {

    /** 三项有效范围各自独立。 */
    record Summary(MemoryMetricStats pss, MemoryMetricStats vss, MemoryMetricStats javaHeap) { }

    /** 单次读取聚合结果。 */
    Summary summary(MemoryQueryFilter filter);

    /** 仅返回选中指标的前二十条运行。 */
    List<MemoryRunsResponse.Item> runs(MemoryQueryFilter filter, String metric);

    List<MemoryTrendAggregate> queryTrend(MemoryQueryFilter filter, String metric, String interval);

    String dataSource();
}
