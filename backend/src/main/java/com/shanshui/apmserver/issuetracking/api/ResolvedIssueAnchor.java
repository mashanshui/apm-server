package com.shanshui.apmserver.issuetracking.api;

import java.time.Instant;

/** 同一应用内的已解决快照。 */
public record ResolvedIssueAnchor(String module, String fingerprintVersion, String fingerprint,
                                  Long fixedVersionCode, String fixedBuildId, Instant resolvedAt) {
    /** 提取跨库关联键。 */
    public TrackedIssueKey key() {
        return new TrackedIssueKey(module, fingerprintVersion, fingerprint);
    }
}
