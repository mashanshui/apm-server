package com.shanshui.apmserver.anr.api;

import java.time.Instant;
import java.util.List;

/** UTC 时间趋势。 */
public record AnrTrend(String granularity, List<Point> points) {
    /** 每桶独立去重。 */
    public record Point(Instant start, long eventCount, long deviceCount) { }
}
