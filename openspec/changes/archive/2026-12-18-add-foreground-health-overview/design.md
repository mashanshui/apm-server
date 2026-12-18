# 应用性能总览详细设计

## Context

现有 CrashReporter.start 在安装处理器时写 app_start。ClickHouseCrashRepository 按发生窗口分别去重启动和崩溃会话，CrashOverviewView 已展示每千会话崩溃率与无崩溃会话率。窗口内崩溃可能来自窗口外启动，且关闭 Crash 后缺少分母。保留该契约，新增独立观测，不双写 app_start，不把历史启动推断成活跃。

2026-12-17 离线定向回归两个类共 16 项，7 项失败。MemoryMetricsTests.ingestion 使用默认系统时钟校验固定在 9 月 8 日的事件，查询却使用固定时钟。NativeSymbolizerProcessTests 第 27 行正常 cat 子进程未成功。两者均需隔离验证。

## Goals / Non-Goals

交付可从分子分母复核的安装级前台 DAU、主进程启动、Crash 和 ANR 发生率，支持趋势、版本筛选及专项跳转。保留后台异常可见性。第一阶段不建设账号 DAU、热启动耗时、跨进程推断、版本质量评分、自动回归问题识别或告警。卡顿和内存提供已有专项入口，不把报告数当作发生率。

## Decisions

### 1. 先恢复测试可信度

用同一 Clock.fixed 注入内存写入与查询，断言每次入库结果和拒绝原因，保留历史边界前后 1ms 用例。若仍失败逐项分析，不改生产历史窗口。Native 先在断言带出受控 reason 和阶段耗时，分别检查脚本执行权限、工作目录、管道关闭、等待及许可释放；单类、组合、全量重复，禁止靠重试转绿或整体放宽超时。

提供根脚本和 CI 调用入口。Java 21 执行 bash backend/gradlew -p backend test，前端 npm ci 后依次 test、typecheck、build，Android 执行受影响模块 testDebugUnitTest。隔离数据库作业加载真实迁移并强制运行总览场景。受控环境预置校验过的 Rhea processor 1.0.4 与 Android SDK，缺依赖明确失败。归档 JUnit、跳过清单及脱敏查询计划，必跑场景跳过视为失败。

### 2. 独立观测链路

聚合入口 PerformanceSdk 完成身份初始化后记录启动时间，读取缓存、RemoteConfigMerger.applySampling、各模块初始化后冻结结果。新增宿主本地开关 healthEnabled，建议默认关闭，由接入方在取得采集授权后开启，独立于 Crash 和 ANR。仅明确识别为应用默认主进程时启动，无法识别则跳过并计数。单模块独立接入暂不覆盖。

沿用 POST /ingest/v1/batches 的 v2 公共信封、App Key、gzip 和逐条确认。新增 eventType=health_observation，专属对象示例：

    "health": {
      "kind": "foreground",
      "jvm": "enabled",
      "native": "failed",
      "anr": "sampled_out"
    }

- kind=start 每次主进程 SDK 初始化成功记录一次，含后台拉起。时间取本次初始化起点。重复初始化按相同启动身份去重。启动次数指 SDK 可观测启动，不能覆盖初始化前退出。
- kind=foreground 使用 ActivityLifecycleCallbacks 中 started 数量大于零表示可见，首次可见、跨日仍可见、次日再次可见各按会话每日最多一条。主线程仅维护状态，按 Asia/Shanghai 自然日安排下一午夜检查，休眠唤醒及生命周期变化重新核对日期。退后台取消定时，关闭时注销。旋转、分屏、前后台反复切换不重复计数。要求 Application.onCreate 早期接入，延迟接入仅从观察到的可见回调开始。
- 每项状态按合并配置关闭 disabled、采样排除 sampled_out、实际安装成功 enabled、请求开启但初始化失败 failed 区分。读取 ANR initResult、JVM 处理器和 Native 实际安装结果，新增内部只读安装状态，不能用非空句柄替代。开关在冷启动生效，不事后套用最新配置。前台事件自带快照，启动丢失仍可统计活跃。
- 复用 TransportSession 和文件持久化原语，独立文件目录与批次，关闭 Crash 仍可发送。后台原子写入，重试保持 eventId、发生时间、身份、版本与状态。建议上限 512 条或 1 MiB、保留 30 天，超限淘汰最旧并计数。断网、429、5xx 和响应丢失退避重试，永久无效逐条隔离，认证失败停止重试直至配置恢复。撤回授权停止采集与发送并清除该队列。失败隔离，日志只含阶段、数量、耗时和原因码。

### 3. 指标口径

时区固定 Asia/Shanghai。D 为应用内设备摘要，S 为 (D, sessionId, processId, buildId, appVersion, versionCode)，保留身份原值。启动与前台仅接受主进程约定 processId=sessionId 的有效 UUID v4。异常必须精确匹配 S，禁止按设备猜测启动。所有集合先过滤应用、版本和发生时间。窗口 [from,to)，按日计算和整段计算各自去重。

| 展示 | 计算 |
|---|---|
| 前台活跃设备 | 有 foreground 的 D 去重，日桶称 DAU，区间称活跃设备数 |
| 主进程启动次数 | 有 start 的 S 去重，另列启动设备数 |
| 某项有效活跃设备 | 至少一次该项 enabled 的 foreground 的 D 去重 |
| 某项设备覆盖率 | 有效活跃设备 / 活跃设备 |
| 某项活跃设备发生率 | 同日同 S 有该项 enabled 的 foreground 且其后当日发生对应异常的 D 去重 / 有效活跃设备 |
| 某项启动发生率 | 本日有该项 enabled 的 start 且启动后当日发生对应异常的 S 去重 / 本日该项 enabled 的启动 S 去重 |
| 无崩溃活跃设备率 | 1 − 综合 Crash 活跃设备发生率 |

整段启动率合并各启动日的同日观察结果，跨日存活不会增加启动，次日异常仅参与次日活跃匹配。设备率整段对每日命中设备取并集再除以每日有效设备并集。当天结果标记未完结。前台后退到后台的异常也可命中，页面明确写「活跃设备当日发生」，不称前台异常。凌晨前启动观察时间更短，提示同日口径局限。

综合 Crash 要求 JVM 与 Native 同时有效，分子为任一种 fatal；另列 JVM、Native 独立指标，避免未启用 Native 的应用失去 JVM 数据。ANR 单独判定。事件按类型及 eventId 去重，多次异常只命中一次设备或启动。各项同时返回全量事件数、按活跃口径匹配事件数及差额，差额包括旧 SDK、子进程、前台前异常、缺失观测和未覆盖样本。只统计实际覆盖群体，不按采样率放大。覆盖率只针对已观测活跃设备，无法说明全量安装覆盖。

无任何数据为 no_data，有事件但对应分母为零为 denominator_insufficient，比例 null；有分母且零命中返回 0。设备率、启动率及覆盖率独立判定。补传重查按发生日修正，不截断超界比例掩盖错误。

### 4. 存储与接收

扩展 EventEnvelope、BatchIngestionService 白名单与分发。校验专属载荷互斥、枚举、应用包、时间、身份和既有批次上限。按现有设备盐仅摘要一次。新建 018_health_observations.sql，表 apm_health_observation 保存 app_id、event_id、event_time、received_time、设备摘要、session_id、process_id、build_id、app_version、version_code、kind、三项状态及幂等版本。无原始设备号、栈或页面名。

沿用 ANR 按应用及事件 ID 固定分区和首次写入胜出策略，ReplacingMergeTree、ORDER BY (app_id,event_id)、event_time minmax、发生时间 TTL 30 天。复用重复判断，冲突不得覆盖原值。按逻辑事件去重后再按 S 和日期合并，不能依赖后台合并已完成。旧数据不回填。

独立查询模块参照 UserAnalysisService 的跨域只读方式。Crash 读取 apm_crash_fact 与原逻辑可见状态，ANR 读取 apm_anr_events 最新有效记录，从 metadata_json 提取 sessionId/processId。只投影必要列，不读取 payload_json、诊断和栈。各来源限制应用和时间，按日、S、类型预分组观测，再关联去重异常，使用 uniqExactIf 与分组集返回整段和日期桶，避免多对多乘积。独立保留无匹配事件。Java 只补日桶和计算比例。设置执行时间、读取量、内存和结果上限，超限整次失败，禁止返回部分统计。

### 5. 查询与界面

GET /api/v1/apps/{appId}/health-overview?from=…&to=…&appVersion=…，时间为 Unix 毫秒，前端默认近 7 个自然日含今天，支持今天、7 日、近 30 个自然日内自定义，起点必须为本地零点，终点为零点或今日查询时刻，最多 30 个日桶。禁止未来终点、非法范围及未知参数。部分日只统计窗口内观测，前端优先提供自然日选择并标出截断。沿用 Session 与应用成员授权、no-store；参数错误 400、未登录 401、无权按应用既有隐藏策略、资源不足 503 可重试。禁止 App Key 查询。

响应含 from、to、zone、generatedAt、summary、days。每桶返回起止、是否部分日、activeDevices、starts、startedDevices、按模块的状态设备数及 metrics。每项 metrics.crash/jvm/native/anr 结构如下，比例为 0 到 1，展示端再格式化：

    {
      "events": 4, "matchedEvents": 3, "unmatchedEvents": 1,
      "coverage": {"numerator": 80, "denominator": 100, "value": 0.8, "status": "ok"},
      "deviceRate": {"numerator": 2, "denominator": 80, "value": 0.025, "status": "ok"},
      "startRate": {"numerator": 3, "denominator": 120, "value": 0.025, "status": "ok"}
    }

状态设备数按状态分别去重，同设备多次启动可跨状态，不能相加。禁止返回明细身份。无崩溃率由设备率推导。一个请求取得整页，同一响应内复用聚合结果。

    应用总览                       日期  版本  刷新
    活跃设备    主进程启动    Crash 设备率    ANR 设备率
    每日活跃与启动趋势        Crash / ANR 发生率趋势
    监控覆盖表   有效设备  覆盖率  设备率  启动率  未匹配事件
    专项分析     Crash     ANR     卡顿     内存

AppListView 默认进入 /apps/:appId/overview，AppLayout 增加首项。保留原专项深链及其切换应用规则。总览切应用清空旧状态，取消在途请求并按请求序号丢弃旧响应。筛选同步 URL，专项只传支持的条件，并注明进入全量异常。卡片显示分子分母，折线空值断开；无观测但有异常提示接入或检查开关，查询失败单独展示重试。版本精确筛选支持手动对照，自动版本比较留待后续阶段。

## Risks / Trade-offs

- 固定集：A 两次启动均活跃，首次全开且两次 JVM 崩溃，第二次 ANR 关闭；B 活跃仅 ANR 开且一次 ANR；C 仅后台启动全开；D 仅旧版崩溃。预期活跃 2、启动 4、综合 Crash 设备率 1/1、启动率 1/3、ANR 设备率 1/2、启动率 1/3，Crash 未匹配 1。补传、重复及顺序打乱保持相同期望。
- 隔离库测试百万观测与十万异常，1/7/30 日、并发 1/5，记录 EXPLAIN、读行、峰值内存和 p95。建议 7 日并发 5 时 p95 ≤2 秒、30 日 ≤5 秒，单查询 ≤512 MiB、超时 8 秒，记录硬件和冷暖缓存。若超限先分析 ANR JSON 和关联计划，再决定是否投影身份列；未达标不开放默认入口。
- 分批发布：测试恢复 → 新表和后端 → 内测 SDK → 核对真机、模拟器与浏览器 → 切换首页。失败先恢复 Crash 默认入口，关闭宿主采集，保持接收端直到队列排空，保留新表按 TTL 到期。旧后端不认识新事件，禁止有发送端时直接降级。启动初期、队列丢失和未接入设备存在观测偏差，页面持续提示。
