package com.shanshui.apmserver.anr.api;

import java.util.UUID;

/** 按应用隔离的 ANR 只读查询。 */
public interface AnrQueries {
    /** 查询指定应用的一次 ANR 现场。 */
    AnrEventDetailResponse event(UUID appId, String eventId);
}
