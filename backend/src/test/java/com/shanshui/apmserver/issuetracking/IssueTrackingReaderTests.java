package com.shanshui.apmserver.issuetracking;

import com.shanshui.apmserver.identity.api.AppMemberLookup;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTrackingReader;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

/** 空集合不会产生数据库或成员查询。 */
class IssueTrackingReaderTests {
    /** 页大小超限与空页均不访问分析库。 */
    @Test
    void boundsVerification() {
        // 不提供客户端，确保校验先行。
        var query = new com.shanshui.apmserver.issuetracking.api.FixVerificationQuery(null, null);
        assertTrue(query.evaluate(null, List.of(), null, null, null).isEmpty());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> query.evaluate(null, Collections.nCopies(21, null), null, null, null));
    }

    /** 两种空输入均直接返回。 */
    @Test
    void skipsEmptyInputs() {
        // 观测两个依赖的调用。
        var manager = mock(EntityManager.class);
        var members = mock(AppMemberLookup.class);
        var reader = new IssueTrackingReader(manager, members);
        assertTrue(reader.findSummaries(UUID.randomUUID(), List.of()).isEmpty());
        assertTrue(reader.findKeysByStatuses(UUID.randomUUID(), "all", Set.of(), 1).isEmpty());
        verifyNoInteractions(manager, members);
    }
}
