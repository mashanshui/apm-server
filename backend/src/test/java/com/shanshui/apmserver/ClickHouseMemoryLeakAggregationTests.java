package com.shanshui.apmserver;

import com.shanshui.apmserver.memory.internal.application.*;
import com.shanshui.apmserver.memory.internal.domain.*;
import com.shanshui.apmserver.memory.internal.persistence.*;
import com.shanshui.apmserver.memory.api.*;
import com.shanshui.apmserver.platform.api.*;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** 真实报告事实验证路径聚合、完整分母与万份多路径报告预算。 */
@Testcontainers
class ClickHouseMemoryLeakAggregationTests {
    /** 固定数据库版本和合成测试账户。 */
    @Container private static final GenericContainer<?> DATABASE = new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_USER","apm_test").withEnv("CLICKHOUSE_PASSWORD","apm_test_password")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT","1").withExposedPorts(8123);
    /** 固定应用和纳秒时间边界。 */
    private static final UUID APP = TestAppIds.id("memory-aggregation");
    /** 选用昨日 UTC，确保固定小时样本始终处于 90 天保留期内。 */
    private static final java.time.LocalDate SAMPLE_DAY = java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1);
    /** 内存参考仓库与 ClickHouse 共享同一天的查询范围。 */
    private static final Instant FROM = SAMPLE_DAY.atStartOfDay().toInstant(java.time.ZoneOffset.UTC), TO = FROM.plusSeconds(86400);
    /** 路径序列化与返回字段核对。 */
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void comparesFullReferenceAndBoundedPages() throws Exception {
        RecordingQueryClient client=client();
        client.execute(Files.readString(Path.of("src/main/resources/db/clickhouse/006_memory_leak_reports.sql")).replace("apm.apm_memory_report","apm_memory_report"));
        client.execute("ALTER TABLE apm_memory_report ADD COLUMN process_id String DEFAULT ''");
        InMemoryMemoryLeakReportRepository reference=new InMemoryMemoryLeakReportRepository(new StorageProperties());
        // 同事件同 signature 重复、跨设备、跨版本、同时间及空报告都与参考逐字段比较。
        for (int index=1;index<=3;index++) {
            List<MemoryLeakPath> paths=index==1?List.of(path("A","first"),path("A","duplicate"),path("B","B"),path("array","array","Primitive Array Size Over Threshold")):List.of(path("A","latest-"+index));
            MemoryLeakReport report=report(APP,index,"v"+index,index<3?"d1":"d2",paths);
            appendRaw(client,report); reference.append(report);
            if(index==1) appendRaw(client,report);
        }
        appendRaw(client,report(TestAppIds.id("other"),4,"other","other",List.of(path("A","other"))));
        // 空引用链报告必须参与应用级列表，并与内存参考结果一致。
        MemoryLeakReport emptyReport = report(APP,5,"empty","d3",List.of());
        appendRaw(client,emptyReport); reference.append(emptyReport);
        // 另一设备仅含大图，复用 A 签名以验证原因和签名必须命中同一路径。
        MemoryLeakReport bitmap = report(APP,6,"bitmap","d5",List.of(path("A","bitmap","Bitmap Size Over Threshold")));
        appendRaw(client,bitmap); reference.append(bitmap);
        for(int index=10;index<140;index++) {
            MemoryLeakReport report=report(APP,index,"v"+index,"d"+(index%4),List.of(path("S"+index,"full-chain")));
            appendRaw(client,report); reference.append(report);
        }
        MemoryLeakReport special=report(APP,200,"special","d4",List.of(path("A%_\\'[]","literal%_\\'[]")));
        appendRaw(client,special); reference.append(special);
        // 两个 UUID 的字符串排序与 ClickHouse 原生 UUID 排序相反，用于核对同时间分页。
        MemoryLeakReport firstByText = withEventId(report(APP,300,"first","d1",List.of(path("UUID-ORDER","first"))),
                UUID.fromString("00000000-0000-4000-8000-ffffffffffff"));
        MemoryLeakReport firstByUuid = withEventId(report(APP,301,"second","d2",List.of(path("UUID-ORDER","second"))),
                UUID.fromString("ffffffff-0000-4000-8000-000000000000"));
        appendRaw(client,firstByText); reference.append(firstByText);
        appendRaw(client,firstByUuid); reference.append(firstByUuid);
        QueryProperties properties=new QueryProperties();
        MemoryLeakQueryService query=new MemoryLeakQueryService(new ClickHouseMemoryLeakReportRepository(client,mapper,properties));
        MemoryLeakQueryService expected=new MemoryLeakQueryService(reference);
        for(String sort:List.of("occurrences","affectedDevices","lastOccurredAt")) for(String order:List.of("asc","desc"))
            for(int size:List.of(1,20,100)) for(int page:List.of(1,2,200,Integer.MAX_VALUE)) {
                var actual=query.issues(filter(null,null),page,size,sort,order);
                var referencePage=expected.issues(filter(null,null),page,size,sort,order);
                assertEquals(referencePage.items(),actual.items()); assertEquals(referencePage.total(),actual.total());
                assertEquals(referencePage.totalOccurrences(),actual.totalOccurrences()); assertEquals(referencePage.totalAffectedDevices(),actual.totalAffectedDevices());
            }
        // SQL 与参考仓储同时验证混合路径、同签名异原因和全量搜索。
        for (var service : List.of(query, expected)) {
            assertEquals(3, service.reports(filter("A", null), 1, 20, true).total());
            assertEquals(4, service.reports(filter("A", null), 1, 20).total());
            assertEquals(0, service.reports(filter("array", null), 1, 20, true).total());
            assertEquals(1, service.reports(filter("array", "Primitive Array"), 1, 20).total());
            assertEquals(1, service.reports(filter(null, "Bitmap"), 1, 20).total());
            assertEquals(0, service.issues(filter(null, "Threshold"),1,20,"occurrences","desc").total());
            assertEquals(137, service.trend(filter(null,null),"hour").points().getFirst().occurrenceCount());
        }
        var a=query.issues(filter("A",null),1,1,"occurrences","desc");
        assertEquals(3,a.totalOccurrences()); assertEquals(3,a.items().getFirst().versions().size());
        assertEquals(expected.issues(filter("A",null),1,1,"occurrences","desc").items(),a.items());
        // 重复路径及重复物理行只算一份报告；同时间按事件 ID 字符串升序。
        for (int page : List.of(1, 2, 3, 4, Integer.MAX_VALUE)) {
            var actualPage = query.reports(filter("A", null), page, 1, true);
            var referencePage = expected.reports(filter("A", null), page, 1, true);
            assertEquals(3, actualPage.total());
            assertEquals(referencePage.items(), actualPage.items());
        }
        assertEquals(UUID.fromString("00000000-0000-4000-8000-000000000001"),
                query.reports(filter("A", null), 1, 1).items().getFirst().eventId());
        assertTrue(query.reports(filter("A", null), 4, 1, true).items().isEmpty());
        // 关键词 B 仅在同签名的大图原因中命中，不能跨路径命中组件 B。
        assertEquals(1, query.reports(filter("A", "B"), 1, 20).total());
        assertTrue(query.reports(filter("A", "B"), 1, 20, true).items().isEmpty());
        assertEquals(expected.reports(filter("A%_\\'[]", "'"), 1, 20).items(),
                query.reports(filter("A%_\\'[]", "'"), 1, 20).items());
        assertEquals(firstByUuid.eventId(), query.reports(filter("UUID-ORDER", null), 1, 1).items().getFirst().eventId());
        assertEquals(expected.reports(filter("UUID-ORDER", null), 1, 1).items(),
                query.reports(filter("UUID-ORDER", null), 1, 1).items());
        assertEquals(expected.reports(filter("UUID-ORDER", null), 2, 1).items(),
                query.reports(filter("UUID-ORDER", null), 2, 1).items());
        // 全量报告包含空引用链、跨物理行去重，并在末页后保留总数。
        for (int page : List.of(1, 2, 7, Integer.MAX_VALUE)) {
            var actualPage = query.reports(filter(null, null), page, 20);
            var referencePage = expected.reports(filter(null, null), page, 20);
            assertEquals(referencePage.total(), actualPage.total());
            assertEquals(referencePage.items(), actualPage.items());
        }
        // 精确维度筛选可以单独找到无引用链报告。
        MemoryLeakQueryFilter emptyVersion = new MemoryLeakQueryFilter(APP, FROM, TO, "empty", null, null,
                null, null, null, null, null, null, null);
        assertEquals(List.of(emptyReport.eventId()), query.reports(emptyVersion, 1, 20).items().stream()
                .map(MemoryLeakReportItem::eventId).toList());
        assertEquals(expected.reports(filter(null, "first"), 1, 20).items(),
                query.reports(filter(null, "first"), 1, 20).items());
        for(String keyword:List.of("%","_","\\","'","[]","literal","referenceType")) {
            assertEquals(expected.issues(filter(null,keyword),1,100,"occurrences","desc").items(),query.issues(filter(null,keyword),1,100,"occurrences","desc").items());
        }
        assertEquals(expected.trend(filter(null,null),"hour").points(),query.trend(filter(null,null),"hour").points());
        assertEquals(0,query.issues(new MemoryLeakQueryFilter(APP,TO,TO.plusSeconds(3600),null,null,null,null,null,null,null,null,null,null),1,20,"occurrences","desc").total());
        QueryProperties tiny=new QueryProperties(); tiny.setMaxResponseBytes(20);
        MemoryLeakQueryService responseLimited=new MemoryLeakQueryService(new ClickHouseMemoryLeakReportRepository(client,mapper,tiny));
        assertEquals("QUERY_RESOURCE_LIMIT",assertThrows(QueryValidationException.class,()->responseLimited.issues(filter(null,null),1,20,"occurrences","desc")).getCode());
        tiny=new QueryProperties(); tiny.setMaxRowsToRead(1);
        MemoryLeakQueryService scanLimited=new MemoryLeakQueryService(new ClickHouseMemoryLeakReportRepository(client,mapper,tiny));
        assertEquals("QUERY_RESOURCE_LIMIT",assertThrows(QueryValidationException.class,()->scanLimited.trend(filter(null,null),"hour")).getCode());
        client.execute("SYSTEM FLUSH LOGS");
        assertEquals(0,mapper.readTree(client.execute("SELECT countIf(position(query,'report_json')>0) AS bodies FROM system.query_log WHERE type='QueryFinish' AND position(query,'expanded AS')>0 AND position(query,'system.query_log')=0 FORMAT JSONEachRow")).path("bodies").asInt());
        // 至少一万份各三条路径的报告：输入由数据库生成，Java 仅接收一个问题页。
        client.execute("TRUNCATE TABLE apm_memory_report");
        String paths=mapper.writeValueAsString(List.of(path("A","a"),path("B","b"),path("C","c")));
        client.execute("INSERT INTO apm_memory_report (app_id,event_id,event_time,received_time,package_name,app_version,version_code,anonymous_device_id,process_name,session_id,build_id,environment,channel,device_model,scene,manufacturer,sdk_int,dump_reason,report_json,gc_paths_json,payload_hash,attachment_bytes) SELECT '"+APP+"',toUUID(concat('00000000-0000-4000-8000-',leftPad(toString(number+1),12,'0'))),toDateTime64('" + SAMPLE_DAY + " 00:00:00',3,'UTC'),toDateTime64('" + SAMPLE_DAY + " 01:00:00',3,'UTC'),'synthetic',concat('v',toString(number%150)),1,concat('d',toString(number%100)),'p','','','production','official','Pixel','s','m',30,'test','invalid report body','"+escape(paths)+"',repeat('0',64),0 FROM numbers(10000)");
        String plan=client.execute("EXPLAIN indexes=1 "+ClickHouseMemoryLeakQuerySql.issues(filter(null,null),1,1,"occurrences","desc").replace(" FORMAT JSONEachRow",""));
        for(int size:List.of(1,100)) {
            var page=query.issues(filter(null,null),1,size,"occurrences","desc"); assertEquals(30000,page.totalOccurrences()); assertEquals(150,page.items().getFirst().versions().size());
        }
        assertEquals(30000,query.trend(filter(null,null),"hour").points().getFirst().occurrenceCount());
        // 对报告列表单独记录主键计划和实际扫描量，验证相同预算在该入口生效。
        String reportSql = ClickHouseMemoryLeakQuerySql.reports(filter("A", null), 1, 20, true);
        // 外层两个标量子查询会在 EXPLAIN 时被折叠；分别检查相同 CTE 的计数和当前页读表计划。
        String cte = reportSql.substring(0, reportSql.indexOf("SELECT (SELECT count() FROM ids) AS total"));
        String pageSql = reportSql.substring(reportSql.indexOf("FROM (SELECT event_id,event_time") + "FROM (".length(),
                reportSql.indexOf(")) AS items"));
        String reportPlan = client.execute("EXPLAIN indexes=1 " + cte + "SELECT count() FROM ids")
                + "\n" + client.execute("EXPLAIN indexes=1 " + cte + pageSql);
        Files.createDirectories(Path.of("build/query-evidence"));
        Files.writeString(Path.of("build/query-evidence/memory-report-list-plan.txt"), reportPlan);
        assertTrue(reportPlan.contains("PrimaryKey") && reportPlan.contains("app_id"), reportPlan);
        var reportPage = query.reports(filter("A", null), 1, 20, true);
        assertEquals(10000, reportPage.total());
        assertEquals(20, reportPage.items().size());
        QueryProperties reportLimit = new QueryProperties(); reportLimit.setMaxRowsToRead(1);
        MemoryLeakQueryService limitedReports = new MemoryLeakQueryService(new ClickHouseMemoryLeakReportRepository(client, mapper, reportLimit));
        assertEquals("QUERY_RESOURCE_LIMIT", assertThrows(QueryValidationException.class,
                () -> limitedReports.reports(filter("A", null), 1, 20, true)).getCode());
        // 无路径筛选的应用列表也必须走应用主键并遵守相同查询预算。
        String allReportSql = ClickHouseMemoryLeakQuerySql.reports(filter(null, null), 1, 20);
        String allCountSql = allReportSql.substring(allReportSql.indexOf("(SELECT count()") + 1,
                allReportSql.indexOf(") AS total"));
        String allPageSql = allReportSql.substring(allReportSql.indexOf("FROM (SELECT event_id,event_time") + "FROM (".length(),
                allReportSql.indexOf(")) AS items"));
        String allPlan = client.execute("EXPLAIN indexes=1 " + allCountSql)
                + "\n" + client.execute("EXPLAIN indexes=1 " + allPageSql);
        assertTrue(allPlan.contains("PrimaryKey") && allPlan.contains("app_id"), allPlan);
        assertEquals(10000, query.reports(filter(null, null), 1, 20).total());
        assertEquals("QUERY_RESOURCE_LIMIT", assertThrows(QueryValidationException.class,
                () -> limitedReports.reports(filter(null, null), 1, 20)).getCode());
        client.execute("SYSTEM FLUSH LOGS");
        String allLog = client.execute("SELECT query_duration_ms,read_rows,read_bytes,memory_usage,result_rows,result_bytes "
                + "FROM system.query_log WHERE type='QueryFinish' AND position(query,'SELECT (SELECT count() FROM apm_memory_report FINAL WHERE')>0 "
                + "AND position(query,'system.query_log')=0 ORDER BY event_time_microseconds DESC LIMIT 1 FORMAT JSONEachRow");
        Files.createDirectories(Path.of("build/query-evidence"));
        Files.writeString(Path.of("build/query-evidence/memory-all-report-list.txt"),
                "ClickHouse 26.7.3.19; 10000 reports; pageSize=20\n" + allPlan + "\n" + allLog);
        client.execute("SYSTEM FLUSH LOGS");
        String reportLog = client.execute("SELECT query_duration_ms,read_rows,read_bytes,memory_usage,result_rows,result_bytes "
                + "FROM system.query_log WHERE type='QueryFinish' AND position(query,'ids AS (SELECT DISTINCT event_id FROM matched)')>0 "
                + "AND position(query,'system.query_log')=0 ORDER BY event_time_microseconds DESC LIMIT 1 FORMAT JSONEachRow");
        Files.createDirectories(Path.of("build/query-evidence"));
        Files.writeString(Path.of("build/query-evidence/memory-report-list.txt"),
                "ClickHouse 26.7.3.19; 10000 reports, three paths each; pageSize=20\n" + reportPlan + "\n" + reportLog);
        client.execute("SYSTEM FLUSH LOGS");
        String log=client.execute("SELECT query,query_duration_ms,read_rows,read_bytes,memory_usage,result_rows,result_bytes FROM system.query_log WHERE type='QueryFinish' AND position(query,'expanded AS')>0 AND position(query,'system.query_log')=0 ORDER BY event_time_microseconds DESC LIMIT 3 FORMAT JSONEachRow");
        Files.createDirectories(Path.of("build/query-evidence")); Files.writeString(Path.of("build/query-evidence/memory.txt"),"ClickHouse 26.7.3.19\n"+plan+"\n"+log+"\n"+client.last(3));
        QueryProperties shortTime=new QueryProperties(); shortTime.setDefaultTimeoutMs(1);
        MemoryLeakQueryService timeLimited=new MemoryLeakQueryService(new ClickHouseMemoryLeakReportRepository(client,mapper,shortTime));
        assertEquals("QUERY_TIMEOUT",assertThrows(QueryValidationException.class,()->timeLimited.issues(filter(null,null),1,20,"occurrences","desc")).getCode());
        client.execute("DROP TABLE apm_memory_report");
        assertThrows(EventStoreUnavailableException.class,()->query.issues(filter(null,null),1,20,"occurrences","desc"));
    }
    /** 构造一条完整引用链，字段全部为合成值。 */
    private MemoryLeakPath path(String signature,String reference) { return path(signature, reference, "B".equals(signature) ? "Fragment Leak" : "Activity Leak"); }
    /** 构造指定原因的路径，便于混合模拟组件与阈值告警。 */
    private MemoryLeakPath path(String signature, String reference, String reason) { return new MemoryLeakPath(signature,"root",reason,1,List.of(new MemoryLeakPathNode("root","static","Root"),new MemoryLeakPathNode(reference,"instance","Class")),""); }
    /** 同一时间的最新路径以事件 UUID 升序选择。 */
    private MemoryLeakReport report(UUID app,int index,String version,String device,List<MemoryLeakPath> paths) {
        return new MemoryLeakReport(app,UUID.fromString("00000000-0000-4000-8000-"+String.format("%012d",index)),FROM,FROM.plusSeconds(index),"synthetic",version,1,device,null,"p",null,null,"production","official","Pixel","s","m",30,"test",mapper.readTree("{}"),paths,"0".repeat(64),null,null,0);
    }
    /** 使用指定 UUID 复制合成报告，其余字段保持不变。 */
    private MemoryLeakReport withEventId(MemoryLeakReport report, UUID eventId) {
        return new MemoryLeakReport(report.appId(), eventId, report.occurredAt(), report.receivedAt(), report.packageName(),
                report.appVersion(), report.versionCode(), report.anonymousDeviceId(), report.processId(), report.processName(),
                report.sessionId(), report.buildId(), report.environment(), report.channel(), report.deviceModel(), report.scene(),
                report.manufacturer(), report.sdkInt(), report.dumpReason(), report.report(), report.paths(), report.payloadHash(),
                report.attachmentDigest(), report.attachmentPath(), report.attachmentBytes());
    }
    /** 直接写事实列并置无效 report_json，证明聚合不读取正文。 */
    private void appendRaw(ClickHouseHttpClient client,MemoryLeakReport report) {
        client.execute("INSERT INTO apm_memory_report (app_id,event_id,event_time,received_time,package_name,app_version,version_code,anonymous_device_id,process_name,session_id,build_id,environment,channel,device_model,scene,manufacturer,sdk_int,dump_reason,report_json,gc_paths_json,payload_hash,attachment_bytes) VALUES ('"+report.appId()+"','"+report.eventId()+"','" + SAMPLE_DAY + " 00:00:00','" + SAMPLE_DAY + " 01:00:00','synthetic','"+report.appVersion()+"',1,'"+report.anonymousDeviceId()+"','p','','','production','official','Pixel','s','m',30,'test','invalid report','"+escape(mapper.writeValueAsString(report.paths()))+"',repeat('0',64),0)");
    }
    /** 固定范围及路径条件。 */
    private MemoryLeakQueryFilter filter(String signature,String keyword) { return new MemoryLeakQueryFilter(APP,FROM,TO,null,null,null,null,null,null,null,null,signature,keyword); }
    /** 仅用于测试 SQL 数据字面量。 */
    private String escape(String value) { return value.replace("\\","\\\\").replace("'","\\'"); }
    /** 独立测试数据库。 */
    private RecordingQueryClient client() {
        ClickHouseProperties properties=new ClickHouseProperties(); properties.setUrl("http://"+DATABASE.getHost()+":"+DATABASE.getMappedPort(8123)); properties.setDatabase("default"); properties.setUsername("apm_test"); properties.setPassword("apm_test_password"); return new RecordingQueryClient(properties);
    }
}
