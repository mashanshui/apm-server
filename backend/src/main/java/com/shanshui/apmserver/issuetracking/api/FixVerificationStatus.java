package com.shanshui.apmserver.issuetracking.api;

/** 修复证据结论，独立于人工状态。 */
public enum FixVerificationStatus {
    NOT_APPLICABLE, NO_REOCCURRENCE, NEEDS_VERIFICATION, REOCCURRED, UNAVAILABLE
}
