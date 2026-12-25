package com.shanshui.apmserver.issuetracking.api;

import java.time.Instant;

/** 胜出证据中发生时间最近的上报。 */
public record FixVerificationSample(String eventId, String appVersion, Long versionCode, String buildId,
                                    Instant occurredAt) {}
