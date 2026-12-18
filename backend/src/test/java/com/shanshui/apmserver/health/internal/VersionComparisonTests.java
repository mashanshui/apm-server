package com.shanshui.apmserver.health.internal;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.platform.api.*;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import tools.jackson.databind.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.shanshui.apmserver.health.internal.VersionComparison.DAY;

/** 真实迁移和确定性样本，不访问业务环境。 */
@Testcontainers
class VersionComparisonTests {
    /** 隔离分析库。 */
    @Container static final GenericContainer<?> DB=new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_SKIP_USER_SETUP","1").withExposedPorts(8123);
    /** 测试连接。 */
    static ClickHouseHttpClient client;
    /** 固定时刻。 */
    final Instant now=Instant.now();
    /** 上海七日前零点。 */
    final long day=now.atZone(HealthOverview.ZONE).toLocalDate().minusDays(7).atStartOfDay(HealthOverview.ZONE).toInstant().toEpochMilli();
    /** 每个场景的独立应用。 */
    final UUID app=UUID.randomUUID();
    /** JSON 断言。 */
    final ObjectMapper mapper=new ObjectMapper();
    /** 三天基准与三天目标。 */
    final Map<String,String> params=new HashMap<>(Map.of("base","B","target","T","baseFrom",""+(day+DAY),
            "baseTo",""+(day+4*DAY),"targetFrom",""+(day+4*DAY),"targetTo",""+(day+7*DAY)));

    /** 加载本次需要的真实迁移。 */
    @BeforeAll static void init() throws Exception {
        // 仅连接临时容器。
        var props=new ClickHouseProperties();
        props.setUrl("http://"+DB.getHost()+":"+DB.getMappedPort(8123));
        props.setDatabase("default");
        props.setUsername("default");
        client=new ClickHouseHttpClient(props);
        for (String file:List.of("008_background_crash_symbolication","013_anr_events","014_anr_symbolication_state","017_anr_groups","018_health_observations"))
            execute(resource("/db/clickhouse/"+file+".sql"));
        props.setDatabase("apm");
    }

    /** 读取固定脚本。 */
    static String resource(String path) throws Exception {
        try (var stream=VersionComparisonTests.class.getResourceAsStream(path)) {
            return new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /** 仅执行测试资源中的固定语句。 */
    static void execute(String script) {
        for (String sql:script.replaceAll("(?m)--.*","").split(";")) if (!sql.isBlank()) client.execute(sql);
    }

    /** 以不同应用标识复用固定集。 */
    void seed() throws Exception {
        execute(resource("/health/versions.sql").replace("@app",app.toString()).replace("@day",""+day));
    }

    /** 执行真实查询。 */
    JsonNode read(String mode,Map<String,String> p) {
        return mapper.valueToTree(new VersionComparison(new HealthOverview(null,client,mapper)).load(app,p,mode,now));
    }

    /** 权限与无效输入不能触发任何分析查询。 */
    @Test void rejectsBeforeRead() {
        // 禁止命中数据库。
        var guarded=mock(ClickHouseHttpClient.class);
        var access=mock(AppAccessControl.class);
        var service=new VersionComparison(new HealthOverview(access,guarded,mapper));
        doThrow(new SecurityException()).when(access).requireView(app,null);
        // 三个入口都必须先校验成员权限。
        var controller=new VersionController(access,service);
        assertThrows(SecurityException.class,()->controller.list(app,params,null));
        assertThrows(SecurityException.class,()->controller.compare(app,params,null));
        assertThrows(SecurityException.class,()->controller.issues(app,params,null));
        for (var entry:Map.of("base","T","target","x".repeat(257),"targetFrom",""+day,"targetTo",""+now.toEpochMilli(),
                "baseFrom",""+(day-30*DAY),"sortBy","bad","module","unknown","page","501").entrySet()) {
            // 一次只修改一个参数。
            var p=new HashMap<>(params);
            p.put(entry.getKey(),entry.getValue());
            assertEquals(400,assertThrows(QueryValidationException.class,()->service.load(app,p,"issues",now)).getStatus());
        }
        verifyNoInteractions(guarded);
        when(guarded.executeQuery(anyString(),any())).thenThrow(new QueryValidationException("QUERY_RESOURCE_LIMIT","超限",422));
        assertEquals(503,assertThrows(QueryValidationException.class,()->service.load(app,params,"issues",now)).getStatus());
    }

    /** 第一阶段对账、空日和精确跨版本归组。 */
    @Test void comparesPublishedGroups() throws Exception {
        seed();
        // 当前状态覆盖旧记录。
        var rows=read("issues",params);
        assertEquals(5,rows.path("total").asInt());
        assertFalse(rows.toString().contains("Version.java"));
        assertFalse(rows.toString().contains("anonymous"));
        // 每组按摘要索引。
        Map<String,JsonNode> groups=new HashMap<>();
        for (var r:rows.path("items")) groups.put(r.path("summary").asString(),r);
        Map.of("P","new_in_window","Q","resurfaced","R","worsened","S","persistent","U","uncomparable")
                .forEach((k,v)->assertEquals(v,groups.get(k).path("category").asString()));
        assertEquals(2,groups.get("Q").at("/target/events").asInt());
        assertEquals("A",groups.get("Q").path("olderName").asString());
        assertEquals(20,groups.get("S").at("/target/events").asInt());
        assertEquals(2,groups.get("S").at("/target/effectiveAffected").asInt());
        assertEquals(0.6,groups.get("R").path("deltaPoints").asDouble(),1e-10);
        assertEquals(3,groups.get("R").path("relativeChange").asDouble(),1e-10);
        // 逐字段核对首版。
        var pair=read("compare",params);
        for (String side:List.of("base","target")) {
            // 原接口窗口。
            var query=Map.of("from",params.get(side+"From"),"to",params.get(side+"To"),"appVersion",params.get(side));
            var old=mapper.valueToTree(new HealthOverview(null,client,mapper).load(app,query,now));
            assertEquals(old.path("summary"),pair.path(side).path("summary"));
            assertEquals(old.path("days"),pair.path(side).path("days"));
            assertEquals("no_data",pair.path(side).at("/days/1/metrics/jvm/deviceRate/status").asString());
        }
        assertTrue(pair.at("/changes/anr.deviceRate/relative").isNull());
        assertEquals(0.2,pair.at("/changes/anr.deviceRate/absolute").asDouble(),1e-8);
        params.put("category","regression");
        params.put("module","jvm");
        assertEquals(1,read("issues",params).path("total").asInt());
        params.clear();
        params.putAll(Map.of("base","B","target","T","baseFrom",""+day,"targetFrom",""+day,
                "baseTo",""+now.toEpochMilli(),"targetTo",""+now.toEpochMilli()));
        assertTrue(read("compare",params).path("partial").asBoolean());
        // 补传基准 P 并发布更新，撤销新增。
        execute("INSERT INTO apm_crash_fact SELECT * REPLACE('late' AS event_id) FROM (SELECT * FROM apm_crash_fact FINAL WHERE app_id='"+app+"' AND event_id='RB00')");
        execute("INSERT INTO apm_crash_state SELECT * REPLACE('late' AS event_id,lower(hex(SHA256('P'))) AS fingerprint) FROM (SELECT * FROM apm_crash_state FINAL WHERE app_id='"+app+"' AND event_id='RB00')");
        assertEquals(0,read("issues",params).at("/counts/new_in_window").asInt());
    }

    /** 事件与安装分别去重，排序先于分页，构建不借用。 */
    @Test void paginatesMergedVersionsAndTemporaryGroups() throws Exception {
        seed();
        execute("INSERT INTO apm_health_observation SELECT * REPLACE(concat(event_id,'x') AS event_id,'other' AS build_id,4 AS version_code) FROM apm_health_observation FINAL WHERE app_id='"+app+"' AND app_version='T'");
        execute("INSERT INTO apm_anr_events (app_id,event_id,event_time,app_version,version_code,build_id,anonymous_device_id,metadata_json) SELECT '"+
                app+"',toString(number),fromUnixTimestamp64Milli("+(day+4*DAY)+"),if(number<25,'T',concat('v',toString(number))),3,'other',hex(SHA256('0')),'{\"sessionId\":\"main\",\"processId\":\"main\"}' FROM numbers(50)");
        // 同码多构建以及同日跨构建事件，不能借用另一包的有效观测。
        execute("INSERT INTO apm_health_observation SELECT * REPLACE('more' AS event_id,'third' AS build_id) FROM (SELECT * FROM apm_health_observation FINAL WHERE app_id='"+app+"' AND event_id='T0')");
        // 全局同值排序与仅异常版本。
        var p=new HashMap<>(Map.of("from",""+day,"to",""+(day+7*DAY)));
        var first=read("list",p);
        assertEquals(28,first.path("total").asInt());
        assertEquals(20,first.path("items").size());
        assertEquals(1000,first.at("/items/0/summary/activeDevices").asInt());
        assertEquals(3,first.at("/items/0/buildCount").asInt());
        assertEquals(2,first.at("/items/0/versionCodeCount").asInt());
        assertEquals(25,first.at("/items/0/summary/metrics/anr/unmatchedEvents").asInt());
        p.put("appVersion","T");
        assertEquals(mapper.valueToTree(new HealthOverview(null,client,mapper).load(app,p,now)).path("summary"),first.at("/items/0/summary"));
        p.remove("appVersion");
        p.put("page","2");
        assertEquals(8,read("list",p).path("items").size());
        // 不可靠事件逐个分页，分类总数不随分页变化。
        params.put("category","uncomparable");
        var one=read("issues",params);
        params.put("page","2");
        var two=read("issues",params);
        assertEquals(26,one.path("total").asInt());
        assertEquals(one.path("counts"),two.path("counts"));
        assertEquals(6,two.path("items").size());
        var ids=new HashSet<String>();
        for (var page:List.of(one,two)) for (var item:page.path("items")) assertTrue(ids.add(item.at("/target/eventId").asString()));
        assertEquals(26,ids.size());
    }

    /** 直接运行正式分类表达式的边界矩阵，避免为每个门槛重复扫描全表。 */
    @Test void classifiesExactThresholds() throws Exception {
        // 替换上游聚合为固定计数，保留实际整数比较。
        String source=resource("/health/version-issues.sql");
        String rule=source.substring(source.indexOf("SELECT *,arrayFilter"),source.indexOf("FROM candidates LEFT JOIN samples"));
        // 基准四台、目标六台，刚好增加 0.2 个百分点和 50%。
        Map<String,Integer> defaults=Map.ofEntries(Map.entry("bd",1000),Map.entry("td",1000),Map.entry("ba",1000),Map.entry("ta",1000),
                Map.entry("bFormal",9),Map.entry("bTotal",10),Map.entry("tFormal",9),Map.entry("tTotal",10),
                Map.entry("tx",6),Map.entry("bx",4),Map.entry("be",4),Map.entry("ordered",1),Map.entry("firstTarget",5),
                Map.entry("t0",4),Map.entry("lastBase",0),Map.entry("maskedJ",0),Map.entry("maskedA",0),Map.entry("lastOlder",0),
                Map.entry("gd",100),Map.entry("ga",200),Map.entry("gapsJ",0),Map.entry("gapsA",0),Map.entry("formal",1));
        // 每行独立覆盖一个或一组边界。
        var cases=List.of(Map.<String,Integer>of(),Map.of("tx",5),Map.of("tx",7),Map.of("tx",4,"bx",1),
                Map.of("tx",5,"bx",1),Map.of("bFormal",8),Map.of("tFormal",10),Map.of("bd",99,"ba",99),
                Map.of("bd",100,"ba",100),Map.of("bd",101,"ba",101),Map.of("bd",850),Map.of("bd",849),Map.of("bd",851),
                Map.of("bd",500,"td",500),Map.of("bd",499,"td",500),Map.of("bd",501,"td",500),
                Map.of("be",0),Map.of("be",0,"ordered",0),Map.of("be",0,"firstTarget",3),Map.of("be",0,"lastBase",1),
                Map.of("be",0,"lastOlder",6),Map.of("be",0,"lastOlder",1),Map.of("be",0,"maskedJ",1),
                Map.of("be",0,"gapsJ",1),Map.of("be",0,"gd",99),Map.of("bx",0),Map.of("tx",0),Map.of("formal",0),
                Map.of("tx",7,"bx",5),Map.of("td",1001,"ta",1001),Map.of("td",999,"ta",999));
        // 期望与表达式独立维护。
        String expected="worsened persistent worsened persistent worsened insufficient worsened insufficient persistent persistent persistent insufficient persistent worsened insufficient worsened new_in_window insufficient insufficient insufficient insufficient resurfaced insufficient insufficient insufficient insufficient insufficient uncomparable persistent persistent worsened";
        for (int i=0;i<cases.size();i++) {
            // 组装无真实事件的单行输入。
            var values=new HashMap<>(defaults);
            values.putAll(cases.get(i));
            String columns=values.entrySet().stream().map(e->"toUInt64("+e.getValue()+") AS "+e.getKey()).collect(java.util.stream.Collectors.joining(","));
            assertEquals(expected.split(" ")[i],client.execute("SELECT category FROM ("+rule+" FROM (SELECT 'jvm' AS module,"+columns+"))").trim(),"边界 "+i);
        }
    }

    /** 补传较早命中、交叉码和未知算法均应保守处理。 */
    @Test void suppressesUncertainHistory() throws Exception {
        seed();
        // 同一目标在窗口前已有命中。
        execute("INSERT INTO apm_anr_events SELECT * REPLACE('early' AS event_id,fromUnixTimestamp64Milli("+(day+3*DAY)+") AS event_time,(SELECT fingerprint FROM apm_anr_symbolication FINAL WHERE app_id='"+app+"' AND event_id='QT0') AS fingerprint,'anr-v1' AS fingerprint_version) FROM (SELECT * FROM apm_anr_events FINAL WHERE app_id='"+app+"' AND event_id='QT0')");
        assertTrue(read("issues",params).toString().contains("TARGET_EARLIER"));
        // 更低版本在目标首次命中后才发生同组，不能倒推复现。
        execute("INSERT INTO apm_anr_events SELECT * REPLACE('later' AS event_id,fromUnixTimestamp64Milli("+(day+6*DAY)+") AS event_time,'A' AS app_version,1 AS version_code) FROM (SELECT * FROM apm_anr_events FINAL WHERE app_id='"+app+"' AND event_id='early')");
        assertTrue(read("issues",params).toString().contains("LATE_HISTORY"));
        // 其他分支复用版本码。
        execute("INSERT INTO apm_health_observation SELECT * REPLACE('skip' AS event_id,'branch' AS app_version) FROM (SELECT * FROM apm_health_observation FINAL WHERE app_id='"+app+"' AND event_id='B0')");
        assertTrue(read("issues",params).toString().contains("ORDER"));
        // 目标和基准归组算法变化，最新状态覆盖旧结果。
        execute("INSERT INTO apm_crash_state SELECT * REPLACE(3 AS state_version,'unknown' AS fingerprint_version) FROM apm_crash_state FINAL WHERE app_id='"+app+"' AND exception_type='R'");
        var changed=read("issues",params);
        assertEquals(2,changed.at("/counts/uncomparable").asInt());
        assertEquals(0,changed.at("/counts/worsened").asInt());
        assertTrue(changed.toString().contains("MASKED"));
        // B 和 T 复用同一个构建号及未知算法，不能把 B 的 R 作为 T 的样本。
        params.put("category","uncomparable");
        params.put("module","jvm");
        var isolated=read("issues",params);
        assertEquals(1,isolated.path("total").asInt());
        assertEquals(0,isolated.at("/items/0/base/events").asInt());
        assertEquals("",isolated.at("/items/0/base/eventId").asString());
        assertEquals(4,isolated.at("/items/0/base/moduleEvents").asInt());
        assertEquals(8,isolated.path("uncomparableEvents").asInt());
    }

    /** JVM 独立分母无需 Native 开启，只有后台命中时不可判定。 */
    @Test void independentJvmAndBackgroundOnly() throws Exception {
        seed();
        // 只保留 JVM，有 P 的三台设备无有效前台匹配。
        execute("ALTER TABLE apm_health_observation UPDATE native='disabled',jvm=if(app_version='T' AND event_id IN ('T0','T1','T2'),'disabled','enabled') WHERE app_id='"+app+"' SETTINGS mutations_sync=1");
        params.put("module","jvm");
        var result=read("issues",params);
        assertTrue(result.toString().contains("UNMATCHED"));
        assertEquals(997,result.at("/items/0/target/effectiveDevices").asInt());
        params.remove("module");
        assertEquals(0,read("compare",params).at("/target/summary/metrics/crash/deviceRate/denominator").asInt());
        // 不读取其他应用事实。
        assertEquals(0,mapper.valueToTree(new VersionComparison(new HealthOverview(null,client,mapper))
                .load(UUID.randomUUID(),params,"issues",now)).path("total").asInt());
    }

    /** 空版本没有可比较的计数，只有异常的旧版本仍保留真实计数。 */
    @Test void distinguishesMissingVersionFromZeroCounts() throws Exception {
        seed();
        params.put("base","missing");
        var empty=read("compare",params);
        assertEquals("no_data",empty.at("/base/summary/metrics/jvm/deviceRate/status").asString());
        assertTrue(empty.at("/changes/activeDevices/absolute").isNull());
        assertTrue(empty.at("/changes/jvm.events/absolute").isNull());
        assertTrue(empty.at("/changes/jvm.events/relative").isNull());
        execute("INSERT INTO apm_anr_events SELECT * REPLACE('old' AS event_id,'missing' AS app_version) FROM (SELECT * FROM apm_anr_events FINAL WHERE app_id='"+app+"' AND event_id='QT0')");
        params.put("baseFrom",params.get("targetFrom"));
        params.put("baseTo",params.get("targetTo"));
        var old=read("compare",params);
        assertEquals("denominator_insufficient",old.at("/base/summary/metrics/anr/deviceRate/status").asString());
        assertEquals(1,old.at("/changes/anr.events/absolute").asDouble());
        assertEquals(1000,old.at("/changes/activeDevices/absolute").asDouble());
        assertTrue(old.at("/changes/anr.deviceRate/absolute").isNull());
    }
}
