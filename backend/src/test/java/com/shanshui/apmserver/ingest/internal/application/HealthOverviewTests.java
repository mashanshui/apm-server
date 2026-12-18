package com.shanshui.apmserver.ingest.internal.application;

import com.shanshui.apmserver.health.internal.HealthOverview;
import com.shanshui.apmserver.ingest.api.*;
import com.shanshui.apmserver.ingest.internal.protocol.EventSchemaValidator;
import com.shanshui.apmserver.platform.api.*;
import com.shanshui.apmserver.telemetry.api.*;
import com.shanshui.apmserver.crash.api.CrashIngestConfiguration;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 在新容器验证从信封、确认到聚合的真实路径。 */
@Testcontainers
class HealthOverviewTests {
    /** 仅使用临时数据库。 */
    @Container static final GenericContainer<?> DB = new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_SKIP_USER_SETUP","1").withExposedPorts(8123);
    /** 固定设备身份。 */
    private final String a=UUID.randomUUID().toString(), b=UUID.randomUUID().toString(), c=UUID.randomUUID().toString();
    /** 隔离应用。 */
    private final UUID app=UUID.randomUUID();
    /** JSON 映射。 */
    private final ObjectMapper mapper=new ObjectMapper();
    /** 合成摘要。 */
    private final AnalysisDeviceKey keys=new AnalysisDeviceKey("test");
    /** 上海昨日零点。 */
    private final long day=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();

    /** 实际迁移及设计样本。 */
    @Test void verifiesCoverage() throws Exception {
        // 测试连接。
        var p=new ClickHouseProperties();
        p.setUrl("http://"+DB.getHost()+":"+DB.getMappedPort(8123));
        p.setDatabase("default");
        p.setUsername("default");
        var client=new ClickHouseHttpClient(p);
        for (String file: List.of("008_background_crash_symbolication","013_anr_events","014_anr_symbolication_state","017_anr_groups","018_health_observations")) {
            try (var stream=getClass().getResourceAsStream("/db/clickhouse/"+file+".sql")) {
                for (String sql:new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).replaceAll("(?m)--.*","").split(";"))
                    if (!sql.isBlank()) client.execute(sql);
            }
        }
        p.setDatabase("apm");
        // 使用服务端真实写入和确认。
        var store=new HealthObservationStore(client,mapper,keys,mock(CrashIngestConfiguration.class));
        // 同一安装两次启动。
        String first=UUID.randomUUID().toString(),second=UUID.randomUUID().toString();
        for (String session:List.of(first,second,b,c)) {
            for (String kind:List.of("start","foreground")) {
                if (session.equals(c) && kind.equals("foreground")) continue;
                // 测试样例经过实际 JSON 映射。
                var event=new EventEnvelope(2,UUID.randomUUID().toString(),"health_observation",day+1,session,session,
                        session.equals(b)?b:session.equals(c)?c:a,"app","1",1,"build","prod","main","15","phone","wifi",
                        null,null,null,null,null,null,null,null,new EventEnvelope.Health(kind,session.equals(b)?"disabled":"enabled",
                        session.equals(b)?"disabled":"enabled",session.equals(second)?"disabled":"enabled"));
                // 实际序列化信封。
                tools.jackson.databind.node.ObjectNode json=mapper.valueToTree(event);
                new EventSchemaValidator().validateEvent(json);
                assertEquals(1,store.append(app,mapper.treeToValue(json,EventEnvelope.class),Instant.now()).appendResult().accepted());
                assertEquals(1,store.append(app,event,Instant.now()).appendResult().duplicate());
                assertThrows(EventValidationException.class,()->HealthObservationStore.validate(
                        mapper.treeToValue(json.deepCopy().put("eventType","crash"),EventEnvelope.class),Instant.now()));
            }
        }
        // 确认丢失后，同 ID 即使换状态也不得覆盖首次写入。
        var lost = new ClickHouseHttpClient(p) {
            /** 持久化后模拟客户端未收到响应。 */
            @Override public String execute(String query,String body) {
                // 先完成真实写入。
                String response=super.execute(query,body);
                if (query.startsWith("INSERT")) throw new EventStoreUnavailableException();
                return response;
            }
        };
        // 独立版本的故障样本。
        var sample = new EventEnvelope(2,UUID.randomUUID().toString(),"health_observation",day+1,c,c,c,
                "app","3",1,"build","prod","main","15","phone","wifi",null,null,null,null,null,null,null,null,
                new EventEnvelope.Health("start","enabled","disabled","disabled"));
        assertThrows(EventStoreUnavailableException.class,()->new HealthObservationStore(lost,mapper,keys,
                mock(CrashIngestConfiguration.class)).append(app,sample,Instant.now()));
        // 改写同一事件的配置，重复提交仍使用原值。
        tools.jackson.databind.node.ObjectNode changed=mapper.valueToTree(sample);
        changed.withObject("/health").put("jvm","failed");
        assertEquals(1,store.append(app,mapper.treeToValue(changed,EventEnvelope.class),Instant.now()).appendResult().duplicate());
        assertEquals("enabled",client.execute("SELECT jvm FROM apm_health_observation WHERE app_version='3'").trim());
        assertTrue(client.execute("SHOW CREATE TABLE apm_health_observation").contains("toIntervalDay(30)"));
        assertThrows(EventValidationException.class,()->HealthObservationStore.validate(sample,Instant.ofEpochMilli(day+1+2592000000L)));
        // 两次同启动异常和一次孤立异常。
        for (int i=0;i<3;i++) {
            // 第三次异常的安装摘要与启动不一致。
            String id=i==2?c:first;
            client.execute("INSERT INTO apm_crash_fact (app_id,event_id,event_time,build_id,app_version,version_code,event_type,crash_kind,crash_fatal,anonymous_device_id,session_id,process_id) SELECT '"
                    +app+"','"+i+"',fromUnixTimestamp64Milli("+(day+2)+"),'build','1',1,'crash','jvm',1,'"+keys.hash(i==2?b:a)+"','"+id+"','"+id+"'");
        }
        client.execute("INSERT INTO apm_crash_state (app_id,event_id,build_id,event_time,symbolication_status,stack_format,grouping_kind) SELECT app_id,event_id,build_id,event_time,'pending','raw_chain','temporary' FROM apm_crash_fact");
        client.execute("INSERT INTO apm_anr_events (app_id,event_id,event_time,build_id,app_version,version_code,anonymous_device_id,metadata_json) SELECT '"
                +app+"','anr',fromUnixTimestamp64Milli("+(day+3)+"),'build','1',1,'"+keys.hash(b)+"','{\"sessionId\":\""+b+"\",\"processId\":\""+b+"\"}'");
        // 只归档受控的执行计划节点和分区计数，禁止导出查询正文与身份。
        String plan=client.execute("EXPLAIN indexes=1 "+HealthOverview.sql(app,day,day+86400000,"1").split(" FORMAT JSONEachRow")[0]);
        // 白名单计划摘要。
        var lines=plan.lines().filter(line -> line.contains("ReadFromMergeTree (apm.apm_")
                || line.strip().matches("(Parts|Granules): [0-9/]+")).toList();
        assertTrue(lines.stream().anyMatch(line -> line.contains("apm_health_observation")));
        // 归档路径。
        var report=java.nio.file.Path.of("build","health-reports","plan.txt");
        java.nio.file.Files.createDirectories(report.getParent());
        java.nio.file.Files.write(report,lines);
        // 总览与隔离过滤。
        var service=new HealthOverview(null,client,mapper);
        // 昨日版本 1。
        var params=Map.of("from",""+day,"to",""+(day+86400000),"appVersion","1");
        // 汇总统计。
        var summary=mapper.valueToTree(service.load(app,params,Instant.now())).path("summary");
        assertEquals(2,summary.path("activeDevices").asInt());
        assertEquals(4,summary.path("starts").asInt());
        // 监控项覆盖。
        var metrics=summary.path("metrics");
        assertEquals(1,metrics.path("crash").path("unmatchedEvents").asInt());
        assertEquals(1.0,metrics.path("crash").path("deviceRate").path("value").asDouble());
        assertEquals(0.5,metrics.path("anr").path("deviceRate").path("value").asDouble());
        for (String module:List.of("anr","crash")) assertEquals(1.0/3,metrics.path(module).path("startRate").path("value").asDouble());
        assertTrue(mapper.writeValueAsString(service.load(UUID.randomUUID(),params,Instant.now())).contains("no_data"));
        // 第二台有效设备进入前台。孤立异常只有启动身份一致，设备不同，不能命中。
        var visibleC = new EventEnvelope(2,UUID.randomUUID().toString(),"health_observation",day+1,c,c,c,
                "app","1",1,"build","prod","main","15","phone","wifi",null,null,null,null,null,null,null,null,
                new EventEnvelope.Health("foreground","enabled","enabled","enabled"));
        store.append(app,visibleC,Instant.now());
        // 两次重复命中只影响一台设备。
        var crash = mapper.valueToTree(service.load(app,params,Instant.now())).at("/summary/metrics/crash");
        assertEquals(3,crash.path("events").asInt());
        assertEquals(2,crash.path("matchedEvents").asInt());
        assertEquals(1,crash.path("unmatchedEvents").asInt());
        assertEquals(1,crash.at("/deviceRate/numerator").asInt());
        assertEquals(2,crash.at("/deviceRate/denominator").asInt());
        assertEquals(0.5,crash.at("/deviceRate/value").asDouble());
        // 昨日前一日启动，昨日仍前台。延迟上报只能归入原日期。
        var priorStart = new EventEnvelope(2,UUID.randomUUID().toString(),"health_observation",day-1,b,b,b,
                "app","2",1,"build","prod","main","15","phone","wifi",null,null,null,null,null,null,null,null,
                new EventEnvelope.Health("start","disabled","disabled","enabled"));
        store.append(app,priorStart,Instant.now());
        // 次日可见但没有再次启动。
        var active = new EventEnvelope(2,UUID.randomUUID().toString(),"health_observation",day+1,b,b,b,
                "app","2",1,"build","prod","main","15","phone","wifi",null,null,null,null,null,null,null,null,
                new EventEnvelope.Health("foreground","disabled","disabled","enabled"));
        client.execute("INSERT INTO apm_anr_events (app_id,event_id,event_time,build_id,app_version,version_code,anonymous_device_id,metadata_json) SELECT app_id,'next-day',event_time,build_id,'2',version_code,anonymous_device_id,metadata_json FROM apm_anr_events WHERE event_id='anr'");
        // 只有异常时无有效分母，迟到的前台观测可以修正原日统计。
        var missing = mapper.valueToTree(service.load(app,Map.of("from",""+day,"to",""+(day+86400000),
                "appVersion","2"),Instant.now())).at("/summary/metrics/anr/deviceRate");
        assertEquals("denominator_insufficient",missing.path("status").asText());
        assertTrue(missing.path("value").isNull());
        store.append(app,active,Instant.now());
        // 原始设备号不出现在持久化列。
        assertEquals("0",client.execute("SELECT count() FROM apm_health_observation WHERE anonymous_device_id='"+b+"'").trim());
        var twoDays=mapper.valueToTree(service.load(app,Map.of("from",""+(day-86400000),"to",""+(day+86400000),"appVersion","2"),Instant.now()));
        assertEquals(1,twoDays.at("/summary/metrics/anr/deviceRate/numerator").asInt());
        assertEquals(0,twoDays.at("/summary/metrics/anr/startRate/numerator").asInt());
        assertEquals(1,twoDays.at("/summary/metrics/anr/startRate/denominator").asInt());
        assertEquals(0,twoDays.at("/days/1/starts").asInt());
        assertThrows(QueryValidationException.class,()->service.load(app,Map.of(),Instant.now()));
        // 超出三十个自然日必须在执行查询前拒绝。
        var guarded = mock(ClickHouseHttpClient.class);
        assertEquals(400,assertThrows(QueryValidationException.class,()->new HealthOverview(null,guarded,mapper)
                .load(app,Map.of("from",""+(day-30*86400000L),"to",""+(day+86400000)),Instant.now())).getStatus());
        org.mockito.Mockito.verifyNoInteractions(guarded);
        // 限额失败不允许返回空数据。
        var unavailable=mock(ClickHouseHttpClient.class);
        when(unavailable.executeQuery(anyString(),any())).thenThrow(new QueryValidationException("LIMIT","限额",408));
        assertEquals(503,assertThrows(QueryValidationException.class,()->new HealthOverview(null,unavailable,mapper)
                .load(app,params,Instant.now())).getStatus());
    }
}
