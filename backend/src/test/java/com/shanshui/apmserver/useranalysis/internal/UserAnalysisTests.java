package com.shanshui.apmserver.useranalysis.internal;

import com.shanshui.apmserver.platform.api.*;
import com.shanshui.apmserver.identity.api.AppAccessControl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 查询契约和独立 ClickHouse 实例验收。 */
class UserAnalysisTests {
    /** 仅用于生成合成身份。 */
    private final AnalysisDeviceKey keys = new AnalysisDeviceKey("test");
    /** 隔离应用。 */
    private final UUID app = UUID.randomUUID();
    /** 九类样本。 */
    private final List<String> types = List.of("app_start","java_crash","native_crash","anr","jank",
            "memory_leak","fps","suspension","memory_peak");
    /** 统一采集时刻。 */
    private final long now = System.currentTimeMillis();
    /** 请求工厂。 */
    private UserAnalysisService.Filter filter(String view,String device,String cursor) {
        return new UserAnalysisService.Filter(view,"receivedAt",now-1000,now+1000,types,device,"","",3,cursor);
    }

    /** 64 位原值不会自动转成摘要模式，空时间线和无权限请求不会访问存储。 */
    @Test void enforcesIdentityAndAuthorization() {
        // 重叠格式的设备标识。
        String raw = "a".repeat(64);
        assertThat(keys.hash(raw)).isNotEqualTo(raw);
        assertThat(AnalysisDeviceKey.normalize(raw)).isEqualTo(raw);
        assertThatThrownBy(()->AnalysisDeviceKey.normalize("device")).isInstanceOf(QueryValidationException.class);
        // 无效条件在执行 SQL 前拒绝。
        var client = mock(ClickHouseHttpClient.class);
        // 待测跨来源查询服务。
        var service = new UserAnalysisService(client,new ObjectMapper(),keys);
        assertThatThrownBy(()->service.query(app,filter("timeline"," ",null))).isInstanceOf(QueryValidationException.class);
        assertThatThrownBy(()->service.query(app,filter("list","","bad"))).isInstanceOf(QueryValidationException.class);
        // 模拟应用权限。
        var access = mock(AppAccessControl.class);
        doThrow(new SecurityException()).when(access).requireView(app,null);
        assertThatThrownBy(()->new UserAnalysisController(access,service).query(app,filter("list","",null),null))
                .isInstanceOf(SecurityException.class);
        // 错误范围、非法类型和过大页面全部拒绝。
        for (var bad : List.of(
                new UserAnalysisService.Filter("list","receivedAt",0,32L*86400000,types,null,null,null,1,null),
                new UserAnalysisService.Filter("list","receivedAt",0,1,List.of("other"),null,null,null,1,null),
                new UserAnalysisService.Filter("list","receivedAt",0,1,List.of(),null,null,null,1,null),
                new UserAnalysisService.Filter("list","receivedAt",0,1,types,null,null,null,101,null))) {
            assertThatThrownBy(()->service.query(app,bad)).isInstanceOf(QueryValidationException.class);
        }
        verifyNoInteractions(client);
        // 整次失败不能返回部分记录。
        when(client.executeQuery(anyString(),any())).thenThrow(new QueryValidationException("QUERY_TIMEOUT","超时",408))
                .thenThrow(new EventStoreUnavailableException());
        assertThatThrownBy(()->service.query(app,filter("list","",null))).isInstanceOf(QueryValidationException.class);
        assertThatThrownBy(()->service.query(app,filter("list","",null))).isInstanceOf(EventStoreUnavailableException.class);
    }

    /** 仅对显式指定的本机一次性空库写入合成样本。 */
    @Test
    @EnabledIfEnvironmentVariable(named="UA_ISOLATED_PORT",matches="[0-9]+")
    void verifiesNineSources() {
        // 独立测试容器连接。
        var config = new ClickHouseProperties();
        config.setUrl("http://127.0.0.1:"+System.getenv("UA_ISOLATED_PORT"));
        config.setUsername("default");
        // 隔离存储客户端。
        var client = new ClickHouseHttpClient(config);
        // 序列化测试数据。
        var mapper = new ObjectMapper();
        // 待测跨来源查询服务。
        var service = new UserAnalysisService(client,mapper,keys);
        // 同时验证主进程与子进程。
        String raw = "b".repeat(64);
        // 主进程运行标识。
        String main = UUID.randomUUID().toString();
        // 子进程运行标识。
        String child = UUID.randomUUID().toString();
        for (var owner : List.of(app,UUID.randomUUID())) {
            for (var device : List.of(raw,"other")) {
                for (var type : types) {
                    // 依据各表真实格式写入。
                    String table = switch(type) {
                        case "anr" -> "anr_events";
                        case "jank" -> "jank_event";
                        case "fps" -> "frame_scene_summary";
                        case "suspension" -> "device_suspension_segment";
                        case "memory_peak" -> "memory_peak_summary";
                        case "memory_leak" -> "memory_report";
                        default -> "crash_fact";
                    };
                    // 当前来源的合成记录。
                    var row = new HashMap<String,Object>();
                    row.put("app_id",owner.toString());
                    row.put("event_id",UUID.randomUUID().toString());
                    row.put("event_time",now-2000);
                    row.put("received_time",now);
                    row.put("anonymous_device_id",keys.hash(device));
                    if (type.equals("anr")) {
                        row.put("metadata_json",mapper.writeValueAsString(Map.of("sessionId",main,"processId",child)));
                    } else {
                        row.put("session_id",main);
                        row.put("process_id",main);
                    }
                    if (table.equals("crash_fact")) {
                        row.put("event_type",type.equals("app_start")?"app_start":"crash");
                        row.put("crash_kind",type.equals("native_crash")?"native":"jvm");
                    }
                    client.execute("INSERT INTO apm_"+table+" FORMAT JSONEachRow",mapper.writeValueAsString(row));
                    if (type.endsWith("_crash")) {
                        client.execute("INSERT INTO apm_crash_state FORMAT JSONEachRow",mapper.writeValueAsString(Map.of(
                                "app_id",owner.toString(),"event_id",row.get("event_id"),"event_time",now-2000,
                                "symbolication_status","pending","stack_format","raw_chain","grouping_kind","temporary")));
                    }
                }
            }
        }
        // 列表允许不传 ID，游标不可跨应用或改动。
        var first = service.query(app,filter("list","",null));
        assertThat(first.items()).hasSize(3);
        assertThatThrownBy(()->service.query(UUID.randomUUID(),filter("list","",first.nextCursor())))
                .isInstanceOf(QueryValidationException.class);
        assertThatThrownBy(()->service.query(app,filter("list","",first.nextCursor()+"1")))
                .isInstanceOf(QueryValidationException.class);
        // 上报窗口内的迟到事件不在发生窗口内。
        assertThat(service.query(app,new UserAnalysisService.Filter("list","occurredAt",now-1000,now+1000,
                types,keys.hash(raw),null,null,50,null)).items()).isEmpty();
        assertThat(service.query(app,new UserAnalysisService.Filter("timeline","occurredAt",now-2000,now,
                types,keys.hash(raw),main,child,50,null)).items()).hasSize(1);
        // 聚合所有续页。
        var found = new ArrayList<String>();
        // 下一批的起点。
        String next = null;
        do {
            // 本次分页响应。
            var page = service.query(app,filter("timeline",keys.hash(raw),next));
            for (var item : page.items()) {
                // 当前监控类型。
                String type = item.get("type").asText();
                found.add(type);
                assertThat(item.get("deviceId").asText()).isEqualTo(keys.hash(raw));
                assertThat(item.get("sessionId").asText()).isEqualTo(main);
                assertThat(item.get("processId").asText()).isEqualTo(type.equals("anr")?child:main);
                assertThat(item.get("occurredAt").asLong()).isEqualTo(now-2000);
                assertThat(item.get("receivedAt").asLong()).isEqualTo(now);
            }
            next = page.nextCursor();
        } while (next!=null && found.size()<12);
        assertThat(found).containsExactlyInAnyOrderElementsOf(types);
        assertThat(service.query(app,filter("list",raw,null)).items()).isEmpty();
        assertThat(service.query(app,filter("list",keys.hash(raw),null)).items()).hasSize(3);
        verifyDelayedAnr(client, mapper, service);
    }

    /** 同一设备跨启动补传，按接收时间筛选后仍按发生时间逐页返回。 */
    private void verifyDelayedAnr(ClickHouseHttpClient client, ObjectMapper mapper, UserAnalysisService service) {
        // 独立设备避免混入九类基准样本。
        String device = keys.hash("delayed");
        for (int index = 0; index < 2; index++) {
            // 两次启动在 ANR 发生前后，接收均早于补传。
            var start = Map.of("app_id", app.toString(), "event_id", "start-" + index, "event_type", "app_start",
                    "event_time", now - 3000 + index * 1000, "received_time", now - 500 + index * 100,
                    "anonymous_device_id", device, "session_id", "run-" + index);
            client.execute("INSERT INTO apm_crash_fact FORMAT JSONEachRow", mapper.writeValueAsString(start));
        }
        // 晚到事件属于第一次启动。
        var delayed = Map.of("app_id", app.toString(), "event_id", "late-anr", "event_time", now - 2500,
                "received_time", now, "anonymous_device_id", device,
                "metadata_json", mapper.writeValueAsString(Map.of("sessionId", "run-0")));
        client.execute("INSERT INTO apm_anr_events FORMAT JSONEachRow", mapper.writeValueAsString(delayed));
        // 单行分页强制补传事件跨页。
        String cursor = null;
        for (String event : List.of("start-0", "late-anr", "start-1")) {
            // 接收窗口不包含任何一条记录的发生时刻。
            var page = service.query(app, new UserAnalysisService.Filter("timeline", "receivedAt", now - 500,
                    now + 1, List.of("app_start", "anr"), device, null, null, 1, cursor));
            assertThat(page.items()).hasSize(1);
            assertThat(page.items().getFirst().get("eventId").asText()).isEqualTo(event);
            assertThat(page.items().getFirst().get("sessionId").asText())
                    .isEqualTo(event.equals("start-1") ? "run-1" : "run-0");
            cursor = page.nextCursor();
        }
        assertThat(cursor).isNull();
    }
}
