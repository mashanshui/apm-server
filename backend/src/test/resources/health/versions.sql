-- 上海前七日依次覆盖历史、基准、目标。
INSERT INTO apm_health_observation (app_id,event_id,event_time,anonymous_device_id,session_id,build_id,app_version,version_code,kind,jvm,native,anr)
SELECT '@app',concat(v,toString(number)),fromUnixTimestamp64Milli(@day+offsetDay*86400000),hex(SHA256(toString(number))),'main','build',v,code,'foreground','enabled','enabled','enabled'
FROM numbers(1000) ARRAY JOIN ['A','B','T'] AS v,[1,2,3] AS code,[0,1,4] AS offsetDay;
INSERT INTO apm_crash_fact (app_id,event_id,event_time,anonymous_device_id,session_id,process_id,build_id,app_version,version_code,event_type,crash_kind,crash_fatal)
SELECT app_id,concat(problem,event_id,toString(dup.number)),event_time+INTERVAL 1 SECOND,anonymous_device_id,'main','main',build_id,app_version,version_code,'crash',if(problem='U','native','jvm'),1
FROM apm_health_observation ARRAY JOIN ['P','R','S','U'] AS problem
CROSS JOIN numbers(10) AS dup
WHERE app_id='@app' AND app_version IN ('B','T') AND (dup.number=0 OR (app_version='T' AND problem='S'))
AND toUInt64OrNull(substring(event_id,2))<multiIf(problem='S',2,problem='R',if(app_version='B',2,8),app_version='B',0,problem='P',3,5);
INSERT INTO apm_crash_state (app_id,event_id,build_id,event_time,state_version,symbolication_status,stack_format,stack_payload,grouping_kind,exception_type,fingerprint,fingerprint_version,symbol_id,symbol_revision,symbol_sha256,processed_at)
SELECT app_id,event_id,build_id,event_time,rev,'symbolicated','retrace_text','at org.example.Version.run(Version.java:10)','resolved',substring(event_id,1,1),lower(hex(SHA256(if(rev=1,event_id,substring(event_id,1,1))))),if(crash_kind='native','native-tmp-v1','resolved-v1'),generateUUIDv4(),1,repeat('a',64),event_time
FROM apm_crash_fact ARRAY JOIN [1,2] AS rev WHERE app_id='@app';
INSERT INTO apm_anr_events (app_id,event_id,event_time,anonymous_device_id,metadata_json,payload_json,build_id,app_version,version_code,fingerprint,fingerprint_version)
SELECT app_id,concat('Q',event_id),event_time+INTERVAL 1 SECOND,anonymous_device_id,toJSONString(map('schemaVersion','2','versionCode',toString(version_code),'appId',toString(app_id),'eventId',concat('Q',event_id),'sessionId','main','processId','main','appVersion',app_version,'buildId',build_id,'occurredAt',formatDateTime(event_time+INTERVAL 1 SECOND,'%FT%TZ','UTC'))),'{"source":"message_timeout","mainThreadStack":"at org.example.Version.run(Version.java:10)","mainThreadStackTruncated":false,"foreground":true}',build_id,app_version,version_code,lower(hex(SHA256(event_id))),'anr-single-v1'
FROM apm_health_observation WHERE app_id='@app' AND app_version IN ('A','T') AND toUInt64OrNull(substring(event_id,2))<2;
INSERT INTO apm_anr_symbolication (app_id,event_id,event_time,section,state_version,view_json,fingerprint,fingerprint_version,summary)
SELECT app_id,event_id,event_time,'main',rev,'{"status":"symbolicated","text":"at org.example.Version.run(Version.java:10)"}',lower(hex(SHA256(if(rev=1,event_id,'["anr-v1","@app",[],["org.example.Version.run"]]')))),'anr-v1','Q'
FROM apm_anr_events ARRAY JOIN [1,2] AS rev WHERE app_id='@app';
