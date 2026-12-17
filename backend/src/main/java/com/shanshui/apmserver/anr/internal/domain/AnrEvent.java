package com.shanshui.apmserver.anr.internal.domain;

import com.shanshui.apmserver.anr.api.AnrPayload;
import com.shanshui.apmserver.telemetry.api.EventMetadata;

/** 已校验并脱敏的不可变 ANR 事件。 */
public record AnrEvent(
        /** 原始事件身份和发生时间。 */ EventMetadata metadata,
        /** 独立 ANR 现场。 */ AnrPayload payload,
        /** 随首次事件固定的基础归组。 */ AnrGroup baseGroup) {
    /** 只根据已清理的内容构建。 */
    public AnrEvent(EventMetadata metadata, AnrPayload payload) {
        this(metadata, payload, AnrGroup.base(metadata.appId(), metadata.eventId(), metadata.appVersion(),
                metadata.versionCode(), metadata.buildId(), payload.mainThreadStack()));
    }
}
