package com.shanshui.apmserver.issuetracking;

import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueState;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueUpdate;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTracking;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTrackingAudit;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** 无数据库依赖的严格字段校验。 */
class IssueUpdateTests {
    /** 测试输入解析器。 */
    private final JsonMapper json = JsonMapper.builder().build();
    /** 固定应用内正式问题。 */
    private final IssueKey key = new IssueKey(UUID.randomUUID(), "jvm", "resolved-v1", "a".repeat(64));

    /** 拒绝非正式模块、临时版本及错误指纹。 */
    @Test
    void rejectsTemporaryKeys() {
        for (String version : List.of("anr-single-v1", "tmp-v1", "anr-tmp-v1", "native-tmp-v1", "resolved-v1")) {
            assertThrows(QueryValidationException.class, () -> new IssueKey(key.appId(), "anr", version, key.fingerprint()));
        }
        for (String fingerprint : List.of("a", "A".repeat(64), "g".repeat(64), "a".repeat(65))) {
            assertThrows(QueryValidationException.class, () -> new IssueKey(key.appId(), "jvm", "resolved-v1", fingerprint));
        }
        assertThrows(QueryValidationException.class, () -> new IssueKey(key.appId(), "native", "resolved-v1", key.fingerprint()));
    }

    /** 拒绝非法组合及宽松类型转换。 */
    @Test
    void rejectsInvalidFields() {
        for (String input : List.of("{}", "[]", "null", "{\"status\":\"OPEN\"}", "{\"expectedVersion\":0}")) {
            assertThrows(QueryValidationException.class, () -> IssueUpdate.parse(json.readTree(input)));
        }
        for (String field : List.of("expectedVersion:-1", "expectedVersion:1.5", "expectedVersion:9223372036854775808",
                "status:'BAD'", "status:0", "resolvedAt:null", "assigneeUserId:'1-2-3-4-5'", "fixedVersionCode:'1'",
                "fixedVersionCode:0", "fixedVersionCode:-1", "fixedBuildId:'build'", "fixedAppVersion:' a'",
                "fixedAppVersion:'a　'", "fixedAppVersion:'a\\tb'", "note:'a\\u0000b'", "note:1",
                "fixedAppVersion:'" + "a".repeat(129) + "'", "note:'" + "a".repeat(2001) + "'",
                "fixedVersionCode:1,\"fixedBuildId\":'" + "b".repeat(257) + "'")) {
            // 以合法请求为基准覆盖单个字段。
            var body = json.readTree("{\"expectedVersion\":0,\"status\":\"OPEN\"}").asObject();
            body.setAll(json.readTree("{\"" + field.replaceFirst(":", "\":").replace("'", "\"") + "}").asObject());
            assertThrows(QueryValidationException.class, () -> IssueUpdate.parse(body), field);
        }
    }

    /** 临界长度、空白清理、相同快照幂等及时间维护。 */
    @Test
    void normalizesAndPreservesSnapshots() {
        // 可选字段显式清空。
        var body = json.readTree("""
                {"expectedVersion":0,"status":"RESOLVED","note":"　 ","fixedBuildId":"","fixedVersionCode":null}
                """).asObject();
        assertNull(IssueUpdate.parse(body).note());
        body.put("note", "  a\nb\t" + "中".repeat(1996) + " ").put("fixedAppVersion", "a".repeat(128))
                .put("fixedBuildId", "b".repeat(256)).put("fixedVersionCode", 1).put("assigneeUserId", key.appId().toString());
        // 固定时钟用于断言快照。
        var update = IssueUpdate.parse(body);
        // 首次解决。
        var state = update.next(IssueState.OPEN, Instant.EPOCH);
        assertEquals(2000, state.note().length());
        // 当前行用于验证幂等写。
        var row = new IssueTracking(key);
        assertTrue(row.change(state, key.appId(), Instant.EPOCH));
        assertFalse(row.change(update.next(state, Instant.now()), key.appId(), Instant.now()));
        // JSON 快照往返保持值相等。
        var audit = new IssueTrackingAudit(key, null, row);
        assertNull(audit.before());
        assertEquals(state, audit.after());
        body.put("status", "OPEN");
        assertNull(IssueUpdate.parse(body).next(state, Instant.now()).resolvedAt());
    }
}
