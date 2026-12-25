package com.shanshui.apmserver.health.internal;

import com.shanshui.apmserver.issuetracking.api.IssueTrackingReadPort;
import com.shanshui.apmserver.issuetracking.api.FixVerificationQuery;
import com.shanshui.apmserver.issuetracking.api.ResolvedIssueAnchor;
import com.shanshui.apmserver.issuetracking.api.TrackedIssueKey;
import com.shanshui.apmserver.issuetracking.api.TrackedIssueSummary;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 无需数据库的状态筛选边界。 */
class VersionTrackingTests {
    /** 不支持的筛选不访问存储，管理库故障不能回退到默认状态。 */
    @Test
    void validatesAndFailsClosed() {
        // 两个存储分别观察。
        var reader = mock(IssueTrackingReadPort.class);
        var client = mock(ClickHouseHttpClient.class);
        var service = new VersionComparison(new HealthOverview(null,client,new ObjectMapper()),reader,mock(FixVerificationQuery.class));
        // 同期昨日窗口。
        var now = Instant.now();
        var app = UUID.randomUUID();
        long end = now.atZone(HealthOverview.ZONE).toLocalDate().atStartOfDay(HealthOverview.ZONE).toInstant().toEpochMilli();
        var params = new HashMap<>(Map.of("base","B","target","T","baseFrom",""+(end-VersionComparison.DAY),
                "targetFrom",""+(end-VersionComparison.DAY),"baseTo",""+end,"targetTo",""+end,"trackingStatus","bad"));
        assertEquals(400,assertThrows(QueryValidationException.class,()->service.load(app,params,"issues",now)).getStatus());
        params.put("trackingStatus","RESOLVED");
        params.put("module","native");
        assertEquals(0L,service.load(app,params,"issues",now).get("total"));
        verifyNoInteractions(reader,client);
        params.remove("module");
        assertEquals(0L,service.load(app,params,"issues",now).get("total"));
        assertEquals("formal=1",VersionIssues.filter(app,"all","OPEN",reader).condition());
        when(reader.findKeysByStatuses(eq(app),eq("all"),anySet(),eq(20000))).thenThrow(new IllegalStateException());
        // 失败发生在分析库执行之前。
        var error = assertThrows(QueryValidationException.class,()->service.load(app,params,"issues",now));
        assertEquals(503,error.getStatus());
        assertEquals("VERSION_COMPARISON_UNAVAILABLE",error.getCode());
        verifyNoInteractions(client);
    }

    /** 构造完整自然日，避免跨零点时两个窗口不一致。 */
    private Map<String,String> issueParams(Instant now, String status) {
        // 上海今日零点。
        long end = now.atZone(HealthOverview.ZONE).toLocalDate().atStartOfDay(HealthOverview.ZONE).toInstant().toEpochMilli();
        return Map.of("base","B","target","T","baseFrom",""+(end-VersionComparison.DAY),
                "targetFrom",""+(end-VersionComparison.DAY),"baseTo",""+end,"targetTo",""+end,"trackingStatus",status);
    }

    /** 合法数量的长构建标识也可能超过传输限制，不能向分析库发请求。 */
    @Test
    void rejectsOversizedAnchorsBeforeExecution() {
        // 15000 条、每条 300 字节，超过 4 MiB。
        var now = Instant.now();
        var app = UUID.randomUUID();
        var anchors = java.util.stream.IntStream.range(0,15000).mapToObj(n -> new ResolvedIssueAnchor(
                "jvm","resolved-v1","%064x".formatted(n),200L,"b".repeat(200),now)).toList();
        // 只有管理库会被访问。
        var reader = mock(IssueTrackingReadPort.class);
        var client = mock(ClickHouseHttpClient.class);
        var verifier = mock(FixVerificationQuery.class);
        var service = new VersionComparison(new HealthOverview(null,client,new ObjectMapper()),reader,verifier);
        when(reader.findResolvedAnchors(app,"all",20000)).thenReturn(anchors);
        for (String status : List.of("reoccurred","needs_verification")) {
            // 与超出键数上限时保持一致。
            var error = assertThrows(QueryValidationException.class,
                    () -> service.load(app,issueParams(now,status),"issues",now));
            assertEquals(422,error.getStatus());
            assertEquals("QUERY_RESOURCE_LIMIT",error.getCode());
        }
        verifyNoInteractions(client,verifier);
    }

    /** 主查询成功后，注入的核验器超时或超限都应返回可重试的版本对比错误。 */
    @Test
    void translatesPageVerificationFailures() {
        // 目标页仅一条已解决记录。
        var app = UUID.randomUUID();
        var now = Instant.now();
        var anchor = new ResolvedIssueAnchor("jvm","resolved-v1","a".repeat(64),2L,"b",Instant.EPOCH);
        var key = anchor.key();
        var mapper = new ObjectMapper();
        var row = mapper.createObjectNode().put("pos",1).put("total",1).put("category","persistent")
                .put("module",key.module()).put("fv",key.fingerprintVersion()).put("fp",key.fingerprint());
        // 主查询与管理库正常响应。
        var reader = mock(IssueTrackingReadPort.class);
        var client = mock(ClickHouseHttpClient.class);
        var verifier = mock(FixVerificationQuery.class);
        var service = new VersionComparison(new HealthOverview(null,client,mapper),reader,verifier);
        when(client.decodeJsonEachRow(any(),eq(mapper))).thenReturn(List.of(row));
        when(reader.findKeysByStatuses(app,"all",Set.of("RESOLVED"),20000)).thenReturn(List.of(key));
        when(reader.findSummaries(app,List.of(key))).thenReturn(Map.of(key,
                new TrackedIssueSummary("RESOLVED",null,null,2L,"b",Instant.EPOCH,now)));
        // 两个入口必须使用注入的同一个查询实例和目标窗口。
        var params = issueParams(now,"all");
        var from = Instant.ofEpochMilli(Long.parseLong(params.get("targetFrom")));
        var to = Instant.ofEpochMilli(Long.parseLong(params.get("targetTo")));
        when(verifier.evaluate(app,List.of(anchor),"T",from,to))
                .thenThrow(new QueryValidationException("QUERY_TIMEOUT","超时",408))
                .thenThrow(new QueryValidationException("QUERY_RESOURCE_LIMIT","超限",422));
        for (String status : List.of("all","RESOLVED")) {
            // 不能返回部分结果或透传分析库错误码。
            var error = assertThrows(QueryValidationException.class,
                    () -> service.load(app,issueParams(now,status),"issues",now));
            assertEquals(503,error.getStatus());
            assertEquals("VERSION_COMPARISON_UNAVAILABLE",error.getCode());
        }
        verify(verifier,times(2)).evaluate(app,List.of(anchor),"T",from,to);
    }

    /** 筛选后状态发生变化，禁止返回与筛选矛盾的页面。 */
    @Test
    void rejectsStaleSummaries() {
        // 模拟查询命中的未建档正式组。
        var app = UUID.randomUUID();
        var key = new TrackedIssueKey("jvm", "resolved-v1", "a".repeat(64));
        var row = new ObjectMapper().createObjectNode().put("pos", 1).put("total", 1)
                .put("module", key.module()).put("fv", key.fingerprintVersion()).put("fp", key.fingerprint())
                .put("category", "worsened");
        // 读取摘要时，该组已被其他用户解决。
        var reader = mock(IssueTrackingReadPort.class);
        var resolved = new TrackedIssueSummary("RESOLVED", null, null, null, null, Instant.now(), Instant.now());
        when(reader.findSummaries(app, List.of(key))).thenReturn(Map.of(key, resolved));
        // 核验筛选后，解决时间、构建、版本码或人工状态改变均需重试。
        var anchor = new ResolvedIssueAnchor(key.module(),key.fingerprintVersion(),key.fingerprint(),2L,"b",Instant.EPOCH);
        var filter = new VersionIssues.Filter("1",List.of(),Map.of(key,anchor));
        for (var changed : List.of(new TrackedIssueSummary("OPEN",null,null,2L,"b",null,null),
                new TrackedIssueSummary("RESOLVED",null,null,3L,"b",Instant.EPOCH,null),
                new TrackedIssueSummary("RESOLVED",null,null,2L,"c",Instant.EPOCH,null),
                new TrackedIssueSummary("RESOLVED",null,null,2L,"b",Instant.now(),null))) {
            when(reader.findSummaries(app,List.of(key))).thenReturn(Map.of(key,changed));
            assertEquals(503,assertThrows(QueryValidationException.class, () -> VersionIssues.fill(
                    new HashMap<>(),List.of(row),0,1,1,app,reader,"reoccurred",filter,null)).getStatus());
        }
        when(reader.findSummaries(app,List.of(key))).thenReturn(Map.of(key,resolved));
        for (String status : List.of("OPEN", "unhandled", "IN_PROGRESS")) {
            // 不能将冲突行静默丢弃。
            var error = assertThrows(QueryValidationException.class, () -> VersionIssues.fill(
                    new HashMap<>(), List.of(row), 0, 1, 1, app, reader, status, new VersionIssues.Filter("1",List.of()), null));
            assertEquals(503, error.getStatus());
            assertEquals("VERSION_COMPARISON_UNAVAILABLE", error.getCode());
        }
    }
}
