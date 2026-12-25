-- 所有用户输入均由调用方编码或白名单校验。日期是上海自然日相对回看起点的序号。
WITH @B AS bv,@T AS tv,@bf AS b0,@bt AS b1,@tf AS t0,@tt AS t1,@h AS h0,
     (x -> intDiv(x-h0,86400000)) AS dayOf,
     ((x,y) -> bitShiftLeft(toUInt64(1),toUInt8(greatest(0,y)))-bitShiftLeft(toUInt64(1),toUInt8(greatest(0,least(x,y))))) AS span,
-- 当前已发布事实，临时指纹按构建隔离。
events AS MATERIALIZED (
    SELECT *,toUnixTimestamp64Milli(event_time) AS ms,dayOf(ms) AS d,
           match(fp,'^[a-f0-9]{64}$') AND reliable AS formal,
           -- 构建号也可能跨名称复用，非正式指纹不得带入其他版本的代表上报。
           if(formal,'',app_version) AS scopeVersion,if(formal,'',build_id) AS scopeBuild,if(fp='',event_id,'') AS singleId,
           app_version=bv AND ms>=b0 AND ms<b1 AS inB,app_version=tv AND ms>=t0 AND ms<t1 AS inT
    FROM (
        SELECT app_version,version_code,build_id,event_id,event_time,unhex(anonymous_device_id) AS dev,
               if(session_id=process_id,session_id,'') AS sid,crash_kind AS module,
               fingerprint AS fp,fingerprint_version AS fv,substringUTF8(exception_type,1,160) AS title,
               crash_kind='jvm' AND grouping_kind='resolved' AND symbolication_status='symbolicated' AND fingerprint_version='resolved-v1' AS reliable
        FROM (SELECT * FROM apm_crash_fact FINAL WHERE @scope AND event_type='crash' AND crash_fatal=1) f
        INNER JOIN (SELECT app_id,event_id,build_id,event_time,fingerprint,fingerprint_version,exception_type,grouping_kind,symbolication_status
                    FROM apm_crash_state FINAL WHERE @scope) s USING(app_id,event_id,build_id,event_time)
        UNION ALL
        SELECT app_version,version_code,build_id,event_id,event_time,unhex(anonymous_device_id),
               if(JSONExtractString(metadata_json,'sessionId')=JSONExtractString(metadata_json,'processId'),JSONExtractString(metadata_json,'sessionId'),''),
               'anr',if(p='',fingerprint,p),if(p='',fingerprint_version,v),substringUTF8(if(p='',summary,label),1,160),
               if(p='',fingerprint_version,v)='anr-v1'
        FROM (SELECT app_id,event_id,event_time,app_version,version_code,build_id,anonymous_device_id,metadata_json,fingerprint,fingerprint_version,summary
              FROM apm_anr_events FINAL WHERE @scope) a
        LEFT JOIN (SELECT app_id,event_id,fingerprint AS p,fingerprint_version AS v,summary AS label
                   FROM apm_anr_symbolication FINAL WHERE @scope AND section='main') s USING(app_id,event_id)
    )
),
-- 只对选中版本的前台记录按同日同会话取最早状态。
sessions AS MATERIALIZED (
    SELECT app_version,version_code,build_id,unhex(anonymous_device_id) AS dev,session_id AS sid,
           dayOf(toUnixTimestamp64Milli(event_time)) AS d,min(toUnixTimestamp64Milli(event_time)) AS fg,
           argMin(jvm,(event_time,jvm))='enabled' AS j,argMin(anr,(event_time,anr))='enabled' AS a,
           argMin(native,(event_time,native))='enabled' AS n
    FROM apm_health_observation FINAL WHERE @scope AND kind='foreground' AND
          ((app_version=bv AND toUnixTimestamp64Milli(event_time)>=b0 AND toUnixTimestamp64Milli(event_time)<b1)
          OR (app_version=tv AND toUnixTimestamp64Milli(event_time)>=t0 AND toUnixTimestamp64Milli(event_time)<t1))
    GROUP BY app_version,version_code,build_id,dev,sid,d
),
-- 回看期内所有名称的版本码和观测完整性。
versions AS MATERIALIZED (
    SELECT app_version,min(lo) AS lowCode,max(hi) AS highCode,max(hasJ) AS hj,max(hasA) AS ha,
           max(badJ) AS uj,max(badA) AS ua,groupBitOr(days) AS observed
    FROM (
        SELECT app_version,min(version_code) AS lo,max(version_code) AS hi,
               max(kind='foreground' AND jvm='enabled') AS hasJ,max(kind='foreground' AND anr='enabled') AS hasA,
               0 AS badJ,0 AS badA,groupBitOrIf(bitShiftLeft(toUInt64(1),dayOf(toUnixTimestamp64Milli(event_time))),kind='foreground') AS days
        FROM apm_health_observation FINAL WHERE @history GROUP BY app_version
        UNION ALL
        SELECT app_version,min(version_code),max(version_code),0,0,max(module='jvm' AND NOT formal),max(module='anr' AND NOT formal),0
        FROM events WHERE ms<t1 GROUP BY app_version
    ) GROUP BY app_version
),
bounds AS (SELECT minIf(lowCode,app_version=bv) AS bl,maxIf(highCode,app_version=bv) AS bh,
                  minIf(lowCode,app_version=tv) AS tl,maxIf(highCode,app_version=tv) AS th FROM versions),
evidence AS (
    SELECT any(bh)<any(tl) AND b0<=t0 AND countIf(lowCode<=0 OR app_version='' OR
           (app_version NOT IN (bv,tv) AND highCode>=bl AND lowCode<=th))=0 AS ordered,
           countIf(highCode<bl) AS olderVersions,bitCount(groupBitOr(observed)) AS historyDays,
           countIf(app_version=bv AND uj) AS maskedJ,countIf(app_version=bv AND ua) AS maskedA,
           countIf(highCode<bl AND (uj OR NOT hj)) AS gapsJ,countIf(highCode<bl AND (ua OR NOT ha)) AS gapsA
    FROM versions CROSS JOIN bounds
),
-- 安装先去重再压缩相同掩码，区间覆盖不能相加每日设备数。
masks AS MATERIALIZED (
    SELECT app_version,module,activeMask,effectiveMask,count() AS devices FROM (
        SELECT app_version,groupBitOr(bitShiftLeft(toUInt64(1),d)) AS activeMask,
               groupBitOrIf(bitShiftLeft(toUInt64(1),d),j) AS jm,
               groupBitOrIf(bitShiftLeft(toUInt64(1),d),a) AS am,
               groupBitOrIf(bitShiftLeft(toUInt64(1),d),n) AS nm
        FROM sessions GROUP BY app_version,dev
    ) ARRAY JOIN ['jvm','anr','native'] AS module,[jm,am,nm] AS effectiveMask
    GROUP BY app_version,module,activeMask,effectiveMask
),
samples AS (
    SELECT module,sumIf(devices,app_version=bv) AS ba,sumIf(devices,app_version=tv) AS ta,
           sumIf(devices,app_version=bv AND effectiveMask!=0) AS bd,sumIf(devices,app_version=tv AND effectiveMask!=0) AS td
    FROM masks GROUP BY module
),
-- 每个问题一行，历史同组命中包含未匹配前台的异常。
groupset AS MATERIALIZED (
    SELECT module,fp,fv,formal,scopeVersion,scopeBuild,singleId,
           countIf(inB AND formal) AS beFormal,countIf(inB AND NOT formal) AS beTemp,
           countIf(inT) AS te,uniqExactIf(dev,inB AND hit) AS bx,uniqExactIf(dev,inT AND hit) AS tx,
           uniqExactIf(dev,inB) AS bu,uniqExactIf(dev,inT) AS tu,
           minIf(ms,inB) AS bf,maxIf(ms,inB) AS bt,minIf(ms,inT) AS tf,maxIf(ms,inT) AS tt,
           minIf(ms,app_version=tv AND ms<t1) AS firstTarget,maxIf(ms,app_version=bv AND ms<t1) AS lastBase,
           maxIf(ms,older) AS lastOlder,argMaxIf(app_version,(ms,event_id),older) AS olderName,uniqExactIf(app_version,older) AS olderCount,
           argMaxIf(tuple(event_id,build_id),(hit,ms,event_id),inB) AS bs,
           argMaxIf(tuple(event_id,build_id),(hit,ms,event_id),inT) AS ts,
           argMaxIf(title,(ms,event_id),inT) AS summary
    FROM (
        SELECT e.module AS module,e.fp AS fp,e.fv AS fv,e.formal AS formal,scopeVersion,scopeBuild,singleId,inB,inT,e.dev AS dev,e.app_version AS app_version,ms,event_id,e.build_id AS build_id,title,fg>0 AND ms>=fg AND multiIf(module='jvm',j,module='anr',a,n) AS hit,
               ms<t1 AND highCode<bl AS older
        FROM events e LEFT JOIN sessions s USING(app_version,version_code,build_id,dev,sid,d)
        LEFT JOIN versions v USING(app_version) CROSS JOIN bounds
        WHERE @module
    )
    GROUP BY module,fp,fv,formal,scopeVersion,scopeBuild,singleId
),
candidates AS MATERIALIZED (
    SELECT *,greatest(dayOf(b0),dayOf(lastOlder)+1) AS gapStart,least(dayOf(b1),dayOf(firstTarget)) AS gapEnd,
           if(formal AND be=0 AND gapStart<gapEnd,span(gapStart,gapEnd),0) AS gap
    FROM (
        SELECT *,beFormal+beTemp AS be,sum(beFormal) OVER w AS bFormal,sum(be) OVER w AS bTotal,
               sumIf(te,formal) OVER w AS tFormal,sum(te) OVER w AS tTotal
        FROM groupset WINDOW w AS (PARTITION BY module)
    ) WHERE te>0
),
intervals AS (
    SELECT module,gap,sumIf(devices,bitAnd(activeMask,gap)!=0) AS ga,sumIf(devices,bitAnd(effectiveMask,gap)!=0) AS gd
    FROM (SELECT DISTINCT module,gap FROM candidates WHERE gap!=0) g
    INNER JOIN (SELECT * FROM masks WHERE app_version=bv) m USING(module)
    GROUP BY module,gap
),
-- 使用整数交叉相乘，避免浮点舍入改变边界。
classified AS (
    SELECT *,arrayFilter(x->x!='',[
        if(least(bd,td)<100,'SAMPLE',''),
        if(bd*2<ba OR td*2<ta,'COVERAGE',''),
        if(abs(toInt128(bd)*ta-toInt128(td)*ba)*20>3*ba*ta,'COVERAGE_GAP',''),
        if(bFormal*10<bTotal*9 OR tFormal*10<tTotal*9,'GROUPING',''),
        if(tx=0 OR (be>0 AND bx=0),'UNMATCHED',''),
        if(be=0 AND NOT ordered,'ORDER',''),
        if(be=0 AND firstTarget<t0,'TARGET_EARLIER',''),
        if(be=0 AND lastBase>0,'BASE_EARLIER',''),
        if(be=0 AND if(module='jvm',maskedJ,maskedA)>0,'MASKED',''),
        if(be=0 AND lastOlder>=firstTarget,'LATE_HISTORY',''),
        if(be=0 AND (gd<100 OR gd*2<ga),'INTERVAL',''),
        if(be=0 AND lastOlder=0 AND if(module='jvm',gapsJ,gapsA)>0,'HISTORY_GAP','')
    ]) AS failures,
    multiIf(NOT formal,'uncomparable',notEmpty(failures),'insufficient',
            be>0 AND tx>=5 AND (toInt128(tx)*bd-toInt128(bx)*td)*500>=bd*td AND tx*bd*2>=bx*td*3,'worsened',
            be>0,'persistent',lastOlder>0,'resurfaced','new_in_window') AS category
    FROM candidates LEFT JOIN samples USING(module) LEFT JOIN intervals USING(module,gap) CROSS JOIN evidence
)
@fixCte
SELECT module,fp,fv,@fixFields summary,category,if(category='insufficient',failures,[category]) AS reasons,
       be,te,bu,tu,bx,tx,ba,ta,bd,td,bf,bt,tf,tt,bs.1 AS bId,bs.2 AS bBuild,ts.1 AS tId,ts.2 AS tBuild,
       bFormal,tFormal,bTotal,tTotal,firstTarget,lastBase,lastOlder,olderName,olderCount,olderVersions,historyDays,
       h0+gapStart*86400000 AS gapFrom,h0+gapEnd*86400000 AS gapTo,ga,gd,
       sumIf(te,category='uncomparable') OVER () AS uncomparableEvents,
       @counts,countIf(@category) OVER () AS total,
       row_number() OVER (ORDER BY (@category) DESC,@sort @order,module,fv,fp,scopeBuild,singleId,formal) AS pos
FROM classified @fixJoin
WHERE @trackingFilter
QUALIFY pos=1 OR (pos BETWEEN @start AND @end AND pos<=total)
ORDER BY pos
SETTINGS enable_materialized_cte=1,max_threads=1,max_block_size=4096,max_bytes_before_external_sort=33554432,
         max_bytes_before_external_group_by=67108864,output_format_json_quote_64bit_integers=0 FORMAT JSONEachRow
