package com.shanshui.apmserver.ingest.internal.application;

import com.shanshui.apmserver.ingest.api.EventEnvelope;
import com.shanshui.apmserver.platform.api.*;
import com.shanshui.apmserver.telemetry.api.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** 校验并幂等保存独立观测，原始安装身份不离开接收层。 */
@Service
public record HealthObservationStore(ClickHouseHttpClient client, ObjectMapper mapper, AnalysisDeviceKey keys,
        com.shanshui.apmserver.crash.api.CrashIngestConfiguration config) {
    /** UTC 毫秒精度写入。 */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);
    /** 可用性状态白名单。 */
    private static final Set<String> STATES = Set.of("enabled","disabled","sampled_out","failed");
    /** 仅记录写入结果。 */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(HealthObservationStore.class);

    /** 公共字段与专属对象在逐事件边界校验。 */
    static void validate(EventEnvelope e, Instant now) {
        // 与 Crash、ANR 共享构建身份长度和空白限制。
        var issues = new ArrayList<ValidationIssue>();
        ApplicationBuildIdentity.validate(e.appVersion(), e.buildId(), issues);
        if (!issues.isEmpty()) throw new EventValidationException(issues);
        // 互斥对象。
        var h = e.health();
        if (!"health_observation".equals(e.eventType()) || h == null || !Integer.valueOf(2).equals(e.schemaVersion())
                || e.crash()!=null || e.anr()!=null || e.jank()!=null || e.memoryPeakSummary()!=null
                || e.frameSceneSummary()!=null || e.foregroundSuspensionSummary()!=null
                || e.attributes()!=null && !e.attributes().isEmpty() || e.measurements()!=null && !e.measurements().isEmpty()
                || !ProcessIdentity.isUuidV4(e.processId()) || !e.processId().equals(e.sessionId())
                || !ProcessIdentity.isUuidV4(e.eventId()) || !ProcessIdentity.isUuidV4(e.anonymousDeviceId())
                || e.versionCode()==null || e.versionCode()<0 || e.occurredAt()==null
                || e.occurredAt()<=now.minus(Duration.ofDays(30)).toEpochMilli()
                || java.util.stream.Stream.of(e.appVersion(),e.buildId(),e.packageName(),e.environment(),e.channel(),
                    e.osVersion(),e.deviceModel()).anyMatch(v -> v==null || v.isBlank() || v.length()>256)
                || !("start".equals(h.kind()) || "foreground".equals(h.kind()))
                || java.util.stream.Stream.of(h.jvm(),h.nativeState(),h.anr()).anyMatch(v -> v==null || !STATES.contains(v))) {
            throw invalid();
        }
    }

    /** 不回显非法身份和状态。 */
    private static EventValidationException invalid() {
        return new EventValidationException(List.of(new ValidationIssue("INVALID_HEALTH","主进程观测字段无效")));
    }

    /** 通过稳定令牌与写后确认处理响应丢失。 */
    public synchronized SignalIngestResult append(UUID app, EventEnvelope e, Instant now) {
        validate(e,now);
        if (e.occurredAt()>now.plusSeconds(60L*config.getMaxFutureSkewMinutes()).toEpochMilli()) throw invalid();
        // 只生成一次摘要。
        String device = keys.hash(e.anonymousDeviceId());
        // 时间与身份均为原事件快照。
        var meta = new EventMetadata(app,e.packageName(),e.eventId(),e.eventType(),Instant.ofEpochMilli(e.occurredAt()),
                now,2,e.sessionId(),e.processId(),device,e.appVersion(),e.versionCode(),e.buildId(),e.environment(),
                e.channel(),e.osVersion(),e.deviceModel(),e.networkType(),null,null);
        // 事件 ID 已限定为 UUID。
        String check = "SELECT 1 FROM apm_health_observation WHERE app_id='"+app+"' AND event_id='"+e.eventId()+"' LIMIT 1";
        try {
            if (!client.execute(check).isBlank()) return new SignalIngestResult(new AppendResult(0,1),meta,null);
            // 仅持久化指标所需列。
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("app_id",app.toString());
            row.put("event_id",e.eventId());
            row.put("event_time",TIME.format(meta.occurredAt()));
            row.put("received_time",TIME.format(now));
            row.put("first_seen_version",Long.MAX_VALUE-now.toEpochMilli());
            row.put("anonymous_device_id",device);
            row.put("session_id",e.sessionId());
            row.put("process_id",e.processId());
            row.put("app_version",e.appVersion());
            row.put("version_code",e.versionCode());
            row.put("build_id",e.buildId());
            row.put("kind",e.health().kind());
            row.put("jvm",e.health().jvm());
            row.put("native",e.health().nativeState());
            row.put("anr",e.health().anr());
            client.execute("INSERT INTO apm_health_observation SETTINGS insert_deduplication_token='"+app+"-"+e.eventId()
                    +"' FORMAT JSONEachRow",mapper.writeValueAsString(row)+"\n");
            if (client.execute(check).isBlank()) throw new EventStoreUnavailableException();
            LOG.info("主进程观测已确认 kind={}",e.health().kind());
            return new SignalIngestResult(new AppendResult(1,0),meta,null);
        } catch (RuntimeException failure) {
            LOG.warn("观测写入未确认 {}",failure.getClass().getSimpleName());
            throw new EventStoreUnavailableException("观测存储暂不可用",failure);
        }
    }
}
