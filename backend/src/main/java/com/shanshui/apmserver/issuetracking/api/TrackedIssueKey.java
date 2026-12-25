package com.shanshui.apmserver.issuetracking.api;

/** 应用内的模块、归组规则和正式指纹。 */
public record TrackedIssueKey(String module, String fingerprintVersion, String fingerprint) {
}
