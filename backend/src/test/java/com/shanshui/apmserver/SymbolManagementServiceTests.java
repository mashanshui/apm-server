package com.shanshui.apmserver;

import com.shanshui.apmserver.symbol.api.SymbolStoreUnavailableException;
import com.shanshui.apmserver.symbol.internal.application.SymbolManagementService;
import com.shanshui.apmserver.symbol.internal.application.SymbolOperationLimiter;
import com.shanshui.apmserver.symbol.internal.application.SymbolRecordWriter;
import com.shanshui.apmserver.symbol.internal.config.SymbolProperties;
import com.shanshui.apmserver.symbol.internal.domain.SymbolFileEntity;
import com.shanshui.apmserver.symbol.internal.persistence.SymbolFileRepository;
import com.shanshui.apmserver.symbol.internal.retrace.R8RetraceEngine;
import com.shanshui.apmserver.symbol.internal.storage.SymbolFileStore;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** 验证文件发布或数据库事务失败时不会破坏当前 mapping。 */
class SymbolManagementServiceTests {

    /** 磁盘发布失败必须清理已经校验的暂存文件。 */
    @Test
    void discardsStagedFileWhenPublishFails() {
        SymbolProperties properties = properties();
        SymbolFileRepository repository = mock(SymbolFileRepository.class);
        SymbolRecordWriter writer = mock(SymbolRecordWriter.class);
        SymbolFileStore store = mock(SymbolFileStore.class);
        R8RetraceEngine retrace = mock(R8RetraceEngine.class);
        SymbolFileStore.StagedFile staged = staged("disk-staged");
        when(store.stage(any(InputStream.class), eq(properties.getMaxFileBytes()))).thenReturn(staged);
        doNothing().when(retrace).validate(staged.path());
        when(repository.versionMapping(any(), eq("1"), eq("release-1"))).thenReturn(Optional.empty());
        when(store.publish(staged)).thenThrow(new SymbolStoreUnavailableException("disk unavailable"));
        SymbolManagementService service = service(repository, writer, store, retrace, properties);

        assertThrows(SymbolStoreUnavailableException.class,
                () -> service.upload(UUID.randomUUID(), UUID.randomUUID(), "1", "release-1",
                        new MockMultipartFile("file", "mapping.txt", "text/plain", "mapping".getBytes())));

        verify(store).discard(staged);
        verifyNoMoreInteractions(writer);
    }

    /** 数据库查询失败时不得发布新文件或删除当前版本。 */
    @Test
    void keepsCurrentFileWhenDatabaseIsUnavailable() {
        SymbolProperties properties = properties();
        SymbolFileRepository repository = mock(SymbolFileRepository.class);
        SymbolRecordWriter writer = mock(SymbolRecordWriter.class);
        SymbolFileStore store = mock(SymbolFileStore.class);
        R8RetraceEngine retrace = mock(R8RetraceEngine.class);
        SymbolFileStore.StagedFile staged = staged("database-staged");
        when(store.stage(any(InputStream.class), eq(properties.getMaxFileBytes()))).thenReturn(staged);
        when(repository.versionMapping(any(), eq("1"), eq("release-2")))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));
        SymbolManagementService service = service(repository, writer, store, retrace, properties);

        assertThrows(SymbolStoreUnavailableException.class,
                () -> service.upload(UUID.randomUUID(), UUID.randomUUID(), "1", "release-2",
                        new MockMultipartFile("file", "mapping.txt", "text/plain", "mapping".getBytes())));

        verify(store).discard(staged);
        verifyNoMoreInteractions(writer);
    }

    /** 替换提交确认未知时保留新旧文件，不能误删可能已被引用的新文件。 */
    @Test
    void preservesBothFilesWhenReplacementCommitIsUnknown() {
        SymbolProperties properties = properties();
        SymbolFileRepository repository = mock(SymbolFileRepository.class);
        SymbolRecordWriter writer = mock(SymbolRecordWriter.class);
        SymbolFileStore store = mock(SymbolFileStore.class);
        R8RetraceEngine retrace = mock(R8RetraceEngine.class);
        UUID appId = UUID.randomUUID();
        UUID symbolId = UUID.randomUUID();
        String oldKey = UUID.randomUUID() + ".mapping";
        String newKey = UUID.randomUUID() + ".mapping";
        SymbolFileEntity current = new SymbolFileEntity(symbolId, appId, "release-3", 1, oldKey,
                "old.txt", 10, "a".repeat(64), UUID.randomUUID(), Instant.now(), Instant.now());
        current.identify("MAPPING", "1", null, null, null, null, null);
        SymbolFileStore.StagedFile staged = staged("replacement-staged");
        when(store.stage(any(InputStream.class), eq(properties.getMaxFileBytes()))).thenReturn(staged);
        when(repository.findById(symbolId)).thenReturn(Optional.of(current));
        when(store.publish(staged)).thenReturn(newKey);
        when(writer.replace(eq(appId), eq(symbolId), any(), eq(1), eq("new.txt"), eq(staged), eq(newKey)))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));
        SymbolManagementService service = service(repository, writer, store, retrace, properties);

        assertThrows(SymbolStoreUnavailableException.class,
                () -> service.replace(appId, symbolId, UUID.randomUUID(), 1,
                        new MockMultipartFile("file", "new.txt", "text/plain", "mapping".getBytes())));

        verify(store, never()).retire(newKey);
        verify(store, never()).retire(oldKey);
    }

    /** 构建插件上传缺少或空白 buildId 时必须直接拒绝，不暂存文件也不调用写入器。 */
    @Test
    void rejectsBuildPluginUploadWithoutBuildId() {
        SymbolProperties properties = properties();
        SymbolFileRepository repository = mock(SymbolFileRepository.class);
        SymbolRecordWriter writer = mock(SymbolRecordWriter.class);
        SymbolFileStore store = mock(SymbolFileStore.class);
        R8RetraceEngine retrace = mock(R8RetraceEngine.class);
        SymbolManagementService service = service(repository, writer, store, retrace, properties);
        MockMultipartFile file = new MockMultipartFile("file", "mapping.txt", "text/plain", "mapping".getBytes());

        var nullBuild = assertThrows(com.shanshui.apmserver.symbol.api.SymbolValidationException.class,
                () -> service.uploadFromBuildPlugin(UUID.randomUUID(), "1.0.0", null, file));
        var blankBuild = assertThrows(com.shanshui.apmserver.symbol.api.SymbolValidationException.class,
                () -> service.uploadFromBuildPlugin(UUID.randomUUID(), "1.0.0", "   ", file));

        org.junit.jupiter.api.Assertions.assertEquals("INVALID_BUILD_ID", nullBuild.getCode());
        org.junit.jupiter.api.Assertions.assertEquals(400, nullBuild.getStatus());
        org.junit.jupiter.api.Assertions.assertEquals("INVALID_BUILD_ID", blankBuild.getCode());
        verifyNoMoreInteractions(store, writer);
    }

    /** 构建插件首次上传合法 mapping 时必须通过无用户标识路径写入 BUILD_PLUGIN 来源。 */
    @Test
    void delegatesBuildPluginUploadToBuildPluginWriter() {
        SymbolProperties properties = properties();
        SymbolFileRepository repository = mock(SymbolFileRepository.class);
        SymbolRecordWriter writer = mock(SymbolRecordWriter.class);
        SymbolFileStore store = mock(SymbolFileStore.class);
        R8RetraceEngine retrace = mock(R8RetraceEngine.class);
        UUID appId = UUID.randomUUID();
        SymbolFileStore.StagedFile staged = staged("plugin-staged");
        String publishedKey = UUID.randomUUID() + ".mapping";
        var expectedMetadata = new com.shanshui.apmserver.symbol.api.SymbolFileMetadata(
                UUID.randomUUID(), appId, "MAPPING", "1.0.0", "build", "1.0.0-1-abc",
                null, null, null, null, null, 1, "mapping.txt", 7, staged.sha256(),
                null, SymbolFileEntity.UPLOAD_SOURCE_BUILD_PLUGIN, Instant.now(), Instant.now());
        when(store.stage(any(InputStream.class), eq(properties.getMaxFileBytes()))).thenReturn(staged);
        doNothing().when(retrace).validate(staged.path());
        when(repository.versionMapping(appId, "1.0.0", "1.0.0-1-abc")).thenReturn(Optional.empty());
        when(store.publish(staged)).thenReturn(publishedKey);
        when(writer.createFromBuildPlugin(appId, "1.0.0", "1.0.0-1-abc", "mapping.txt", staged, publishedKey))
                .thenReturn(expectedMetadata);
        SymbolManagementService service = service(repository, writer, store, retrace, properties);

        SymbolManagementService.UploadResult result = service.uploadFromBuildPlugin(
                appId, "1.0.0", "1.0.0-1-abc",
                new MockMultipartFile("file", "mapping.txt", "text/plain", "mapping".getBytes()));

        org.junit.jupiter.api.Assertions.assertTrue(result.created());
        org.junit.jupiter.api.Assertions.assertNull(result.metadata().uploadedBy());
        org.junit.jupiter.api.Assertions.assertEquals(SymbolFileEntity.UPLOAD_SOURCE_BUILD_PLUGIN, result.metadata().uploadSource());
        verify(writer).createFromBuildPlugin(appId, "1.0.0", "1.0.0-1-abc", "mapping.txt", staged, publishedKey);
    }

    /** 构造服务测试使用的配置。 */
    private SymbolProperties properties() {
        SymbolProperties properties = new SymbolProperties();
        properties.setMaxFileBytes(1024);
        properties.setMaxOutputBytes(1024);
        properties.setMaxConcurrentOperations(1);
        properties.setDirectory("build/test-symbols");
        return properties;
    }

    /** 构造服务并注入可替换的文件、数据库和 Retrace 依赖。 */
    private SymbolManagementService service(SymbolFileRepository repository, SymbolRecordWriter writer,
                                            SymbolFileStore store, R8RetraceEngine retrace,
                                            SymbolProperties properties) {
        return new SymbolManagementService(repository, writer, new SymbolOperationLimiter(properties),
                store, retrace, properties);
    }

    /** 创建一个只用于事务失败测试的暂存文件描述。 */
    private SymbolFileStore.StagedFile staged(String name) {
        return new SymbolFileStore.StagedFile(Path.of("build", name + ".mapping"), 7, "b".repeat(64));
    }
}
