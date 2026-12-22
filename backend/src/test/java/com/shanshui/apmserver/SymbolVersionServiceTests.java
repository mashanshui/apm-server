package com.shanshui.apmserver;

import com.shanshui.apmserver.crash.api.CrashSymbolicationWork;
import com.shanshui.apmserver.symbol.api.SymbolStoreUnavailableException;
import com.shanshui.apmserver.symbol.api.SymbolValidationException;
import com.shanshui.apmserver.symbol.api.SymbolVersionPage;
import com.shanshui.apmserver.symbol.api.SymbolVersionProgress;
import com.shanshui.apmserver.symbol.api.SymbolVersionSummary;
import com.shanshui.apmserver.symbol.internal.application.SymbolVersionService;
import com.shanshui.apmserver.symbol.internal.persistence.SymbolVersionQueryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证按应用版本聚合分页、游标绑定与按版本双进度查询的业务规则。 */
class SymbolVersionServiceTests {

    /** 校验非法筛选组合、分页上限及跨筛选游标。 */
    @Test
    void validatesFiltersLimitAndCursorBinding() {
        SymbolVersionQueryRepository repository = mock(SymbolVersionQueryRepository.class);
        CrashSymbolicationWork work = mock(CrashSymbolicationWork.class);
        SymbolVersionService service = new SymbolVersionService(repository, work);
        UUID appId = UUID.randomUUID();

        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, "UNKNOWN", null, null, null));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, " 1.0 ", null, null, null, null));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, null, "mips", null, null));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, "MAPPING", "arm64-v8a", null, null));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, null, null, null, 0));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, null, null, null, 201));

        Instant firstTime = Instant.parse("2026-11-14T13:57:00.123456Z");
        Instant secondTime = Instant.parse("2026-11-13T13:57:00.000000Z");
        SymbolVersionSummary first = new SymbolVersionSummary("2.0:rc/1", true, 1, 2, 3, List.of("arm64-v8a"), firstTime);
        SymbolVersionSummary second = new SymbolVersionSummary("1.0", false, 0, 0, 1, List.of("x86"), secondTime);
        when(repository.findVersionPage(eq(appId), isNull(), isNull(), isNull(), isNull(), isNull(), eq(2)))
                .thenReturn(List.of(first, second));
        when(repository.countLegacyUnversioned(appId)).thenReturn(4L);

        SymbolVersionPage page = service.listVersions(appId, null, null, null, null, 1);
        assertEquals(1, page.items().size());
        assertEquals(4L, page.legacyUnversionedCount());
        assertNotNull(page.nextCursor());

        // 筛选变化或篡改游标必须显式拒绝。
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, "NATIVE_SO", null, page.nextCursor(), 1));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, null, "arm64-v8a", page.nextCursor(), 1));
        assertThrows(SymbolValidationException.class,
                () -> service.listVersions(appId, null, null, null, "broken.cursor", 1));

        // 合法游标解码后保留完整微秒与含冒号/斜杠的版本号。
        when(repository.findVersionPage(eq(appId), isNull(), isNull(), isNull(), eq(firstTime), eq("2.0:rc/1"), eq(2)))
                .thenReturn(List.of(second));
        SymbolVersionPage nextPage = service.listVersions(appId, null, null, null, page.nextCursor(), 1);
        assertEquals(1, nextPage.items().size());
        assertEquals("1.0", nextPage.items().getFirst().appVersion());
        assertNull(nextPage.nextCursor());
        verify(repository).findVersionPage(appId, null, null, null, firstTime, "2.0:rc/1", 2);
    }

    /** 按版本查询双进度并包装数据库故障。 */
    @Test
    void loadsCombinedVersionProgressAndWrapsDatabaseFailures() {
        SymbolVersionQueryRepository repository = mock(SymbolVersionQueryRepository.class);
        CrashSymbolicationWork work = mock(CrashSymbolicationWork.class);
        SymbolVersionService service = new SymbolVersionService(repository, work);
        UUID appId = UUID.randomUUID();

        var jvm = new CrashSymbolicationWork.Progress("queued", 3, 1, Instant.parse("2026-11-14T10:00:00Z"), null);
        var nativeProgress = new CrashSymbolicationWork.NativeProgress("native", "running", 5, 0, Instant.parse("2026-11-14T10:01:00Z"), null);
        when(work.progress(appId, "1.1")).thenReturn(jvm);
        when(work.nativeProgress(appId, "1.1")).thenReturn(nativeProgress);

        SymbolVersionProgress result = service.progress(appId, "1.1");
        assertEquals("1.1", result.appVersion());
        assertEquals(jvm, result.jvm());
        assertEquals(nativeProgress, result.nativeProgress());

        assertThrows(SymbolValidationException.class, () -> service.progress(appId, ""));
        assertThrows(SymbolValidationException.class, () -> service.progress(appId, " 1.1"));

        when(repository.findVersionPage(any(), any(), any(), any(), any(), any(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThrows(SymbolStoreUnavailableException.class,
                () -> service.listVersions(appId, null, null, null, null, null));

        when(work.progress(appId, "2.0")).thenThrow(new DataAccessResourceFailureException("db down"));
        assertThrows(SymbolStoreUnavailableException.class, () -> service.progress(appId, "2.0"));
    }
}
