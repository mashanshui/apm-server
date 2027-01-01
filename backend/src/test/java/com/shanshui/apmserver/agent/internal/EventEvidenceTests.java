package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.platform.api.QueryValidationException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证所有现场共用的分区、脱敏及两种大小边界。 */
class EventEvidenceTests {
    /** 各事件独立构造主片段和缺失分区。 */
    @ParameterizedTest
    @CsvSource({"crash,crash-stack", "crash,native-stack", "anr,anr-main-stack", "jank,jank-call-tree", "memory-leak,memory-leak-paths"})
    void boundaries(String type, String fragment) {
        var app = UUID.randomUUID(); // 合成身份。
        var mapper = new ObjectMapper(); // 本地序列化。
        var provider = mock(EventEvidenceProvider.class); // 固定已读取的现场。
        var jdbc = mock(JdbcTemplate.class); // 模拟 JSONB 展开。
        var event = mapper.createObjectNode().put("appId", app.toString()).put("eventId", "id").put("sessionId", "hidden");
        var snapshot = new EventEvidenceProvider.Snapshot(event); // 分区副本。
        snapshot.add(fragment, "test", mapper.createObjectNode().put("processId","hidden").put("anonymousDeviceId","hidden"));
        snapshot.sections.put("threads", null);
        when(provider.read(app, AnalysisEventType.parse(type), "id")).thenReturn(snapshot);
        var service = new AnalysisReportService(null, provider, jdbc, mapper, null, 1024); // 小上限便于验证。
        when(jdbc.queryForObject(anyString(), eq(Integer.class), anyString())).thenReturn(500);
        String body = service.evidence(app, type, "id", null); // 主证据。
        assertFalse(body.contains("hidden"));
        assertTrue(body.contains(fragment));
        assertEquals(400, assertThrows(QueryValidationException.class, () -> service.evidence(app,type,"id","other")).getStatus());
        assertEquals(404, assertThrows(QueryValidationException.class, () -> service.evidence(app,type,"id","threads")).getStatus());
        when(jdbc.queryForObject(anyString(), eq(Integer.class), anyString())).thenReturn(1025);
        assertEquals(422, assertThrows(QueryValidationException.class, () -> service.evidence(app,type,"id",null)).getStatus());
        reset(jdbc);
        event.put("large", "大".repeat(400));
        assertEquals(422, assertThrows(QueryValidationException.class, () -> service.evidence(app,type,"id",null)).getStatus());
        verifyNoInteractions(jdbc);
    }

    /** 未知类型和旧复数路由均拒绝。 */
    @Test
    void rejectsUnknownType() {
        assertEquals(400, assertThrows(QueryValidationException.class, () -> AnalysisEventType.parse("crashes")).getStatus());
    }
}
