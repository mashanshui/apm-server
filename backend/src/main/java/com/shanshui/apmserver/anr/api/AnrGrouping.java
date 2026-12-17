package com.shanshui.apmserver.anr.api;

/** 可公开的当前归组和安全摘要。 */
public record AnrGrouping(String fingerprint, String fingerprintVersion, String status, String summary) { }
