package com.shanshui.apmserver.issuetracking.internal.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.UUID;

/** 正式归组在应用内的稳定身份。 */
@Embeddable
public record IssueKey(
        @Column(name = "app_id") UUID appId,
        @Column(name = "module") String module,
        @Column(name = "fingerprint_version") String fingerprintVersion,
        @Column(name = "fingerprint") String fingerprint) {
    /** 仅接收正式指纹，不依赖遥测保留期。 */
    public IssueKey {
        if (!(("jvm".equals(module) && "resolved-v1".equals(fingerprintVersion))
                || ("anr".equals(module) && "anr-v1".equals(fingerprintVersion)))
                || fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw IssueUpdate.invalid();
        }
    }
}
