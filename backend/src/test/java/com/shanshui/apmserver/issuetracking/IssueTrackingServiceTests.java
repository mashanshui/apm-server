package com.shanshui.apmserver.issuetracking;

import com.shanshui.apmserver.issuetracking.api.FixVerificationQuery;
import com.shanshui.apmserver.issuetracking.internal.application.*;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

/** 未解决的问题不访问分析库。 */
class IssueTrackingServiceTests {
    /** 三种人工状态都直接返回事务结果。 */
    @Test void skipsNonResolved() {
        // 分离两个存储调用。
        var transactions = mock(IssueTrackingTransactions.class);
        var query = mock(FixVerificationQuery.class);
        var service = new IssueTrackingService(transactions, Optional.of(query));
        // 同一正式归组。
        var key = new IssueKey(UUID.randomUUID(), "anr", "anr-v1", "a".repeat(64));
        for (var status : List.of("OPEN", "IN_PROGRESS", "IGNORED")) {
            // 当前状态快照。
            var view = mock(IssueView.class);
            when(view.status()).thenReturn(status);
            when(transactions.read(key)).thenReturn(view);
            assertSame(view, service.read(key));
        }
        verifyNoInteractions(query);
    }
}
