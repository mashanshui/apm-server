# API、数据模型与状态管理

## 页面与请求入口

接口路径、HTTP 方法、字段和错误语义统一查[正式 API](../../../docs/api/README.md)。从[路由表](03-页面路由与交互.md#路由表)定位页面后，按下表查找请求源码与正式契约（公共传输与错误解析统一经过 [http.ts](../../src/api/http.ts)）：

| 场景 | 请求源码 | 正式契约 |
|---|---|---|
| 登录、用户与应用管理 | [authApi.ts](../../src/api/authApi.ts)、[appApi.ts](../../src/api/appApi.ts)、[platformUserApi.ts](../../src/api/platformUserApi.ts)、[appMemberApi.ts](../../src/api/appMemberApi.ts) | [会话、用户与应用管理](../../../docs/api/app-api.md) |
| 应用总览 | [HealthOverviewView.vue](../../src/views/HealthOverviewView.vue)（直连 `http.ts`） | [应用总览](../../../docs/api/health-overview-api.md) |
| 版本质量对比 | [VersionAnalysisView.vue](../../src/views/VersionAnalysisView.vue)、[versionAnalysis.ts](../../src/views/versionAnalysis.ts)（直连 `http.ts`） | [版本质量对比](../../../docs/api/version-comparison-api.md) |
| 用户分析 | [UserAnalysisView.vue](../../src/views/UserAnalysisView.vue)（直连 `http.ts`）、[userAnalysis.ts](../../src/api/userAnalysis.ts)（同时供 [AnrPrecursorJankPanel.vue](../../src/components/AnrPrecursorJankPanel.vue) 调用） | [用户分析](../../../docs/api/user-analysis-api.md) |
| SDK 远程配置 | [sdkConfig.ts](../../src/api/sdkConfig.ts) | [配置管理](../../../docs/api/sdk-remote-config-api.md#控制台管理接口) |
| Crash 与诊断校验 | [crashApi.ts](../../src/api/crashApi.ts)、[crashDiagnostics.ts](../../src/api/crashDiagnostics.ts) | [Crash](../../../docs/api/crash-api.md) |
| ANR | [anrApi.ts](../../src/api/anrApi.ts) | [ANR](../../../docs/api/anr-api.md) |
| 问题跟踪与成员候选 | [issueTrackingApi.ts](../../src/api/issueTrackingApi.ts) | [问题跟踪](../../../docs/api/issue-tracking-api.md) |
| 卡顿、FPS 与挂起率 | [jankApi.ts](../../src/api/jankApi.ts) | [卡顿指标](../../../docs/api/jank-server-api.md) |
| 内存峰值与泄漏报告 | [memoryApi.ts](../../src/api/memoryApi.ts)、[memoryLeakApi.ts](../../src/api/memoryLeakApi.ts) | [峰值](../../../docs/api/memory-metrics-api.md)、[报告](../../../docs/api/memory-leak-reports-api.md) |
| 符号表管理 | [symbolApi.ts](../../src/api/symbolApi.ts) | [符号表](../../../docs/api/symbol-api.md) |
| 应用 Agent Token | [queryTokenApi.ts](../../src/api/queryTokenApi.ts) | [应用 Agent Token](../../../docs/api/query-token-api.md) |
| 单事件 AI分析 | [analysisApi.ts](../../src/api/analysisApi.ts) | [单事件分析](../../../docs/api/analysis-api.md) |

## 请求约定

- **基地址与编码**：API 基地址来自 `VITE_API_BASE_URL`，未配置时使用当前站点相对路径。应用 ID、指纹、签名、版本和事件 ID 等路径段统一使用 `pathSegment`（`encodeURIComponent`）。
- **请求头与凭据**：JSON 请求统一经 `requestJson` 发送 `Accept: application/json` 与 `credentials: 'include'`（携带同源 Session Cookie）；对非 `FormData` 请求体自动设置 `Content-Type: application/json`，对 `FormData`（如符号表上传）不强制设置 JSON `Content-Type`。二进制附件下载统一经 `requestBlob` 携带 `credentials: 'include'` 并解析 `Content-Disposition` 附件名，复用相同的错误解析与 `401 -> apm:auth-expired` 处理。
- **CSRF 机制与登录后衔接**：所有状态变更请求（除 `GET`/`HEAD`/`OPTIONS` 外的 `POST`/`PATCH`/`PUT`/`DELETE`）在发起时实时从 `XSRF-TOKEN` Cookie 读取最新值并写入 `X-XSRF-TOKEN`，不缓存登录前旧值，登录、退出及各类写操作均不绕过 CSRF。
- **路径隔离与凭据约束**：所有应用分析与管理请求只在路径绑定 `appId`，不发送 `X-App-Id`、`X-User-App-Ids` 或 Android 上报头 `X-App-Key`。应用创建请求仅 `packageName` 必填，`name`/`description` 可选；应用更新（`AppUpdateRequest`）由 `appApi.update` 原样序列化，`null` 明确清空描述，省略字段不补空。应用凭据与应用 Agent Token 的隔离边界统一见[凭据与外部查询](07-部署安全与运行边界.md#凭据与外部查询)。
- **参数白名单**：空字符串、`undefined` 和 `null` 不进入查询参数。Crash、ANR、卡顿（公共与指标拆分）、内存运行峰值（剔除 FD/32-64 位/多维参数）和内存泄漏报告（按 issues/trend/reports/allReports 区分）分别在对应 API 模块维护查询参数白名单。

## 响应校验与页面消费

- **Crash 与诊断协议校验**：`crashApi.ts` 严格校验 `pending`/`failed`/`symbolicated` 三态、归组（`temporary` 必须带 `buildId`）、单份 `stack`、成功实际来源及可选不可变原始异常链 `rawStack`，拒绝旧双份切换字段或无来源成功响应并抛出 `PROTOCOL_INVALID`。`crashDiagnostics.ts` 校验诊断分区、Java 字符串 ID、Native 系统 TID、空帧、`raw_frames`/`retrace_text` 与可选不可变原始帧 `rawFrames`；Native 主栈仅接受 `native_stack` 并按模块引用、位宽、精确地址、逐帧状态、关联 Java 栈（含可选 `rawFrames`）与计数联合校验，未知或损坏结构报协议错误而不猜成空现场，合法零值保留。
- **单事件分析协议与 Skill 下载**：`analysisApi.list(appId, eventType, eventId, page, signal)` 仅请求只读分页接口（`/api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports`，`cache: 'no-store'`），严格校验每条主报告及每条挂接修复记录均为版本 6、`eventType` 与当前事件一致、归属匹配当前 `appId`/`eventId`、未过期记录携带 `toolVersion='0.7.0'` 且不含旧 `runId` 字段、过期记录正文必须为空；任何旧格式或归属异常均抛出 `PROTOCOL_INVALID`（`status: 502`）。`analysisApi.downloadAnalyzeSkill` 经 `requestBlob` 请求 `/api/v1/agent-skills/apm-analyze/download` 下载预填当前站点 `platformUrl` 的 Skill ZIP（缺省附件名兜底 `apm-analyze.zip`）。完整交互与自报字段语义见[单事件本地分析](local-analysis.md)。
- **内存峰值与泄漏报告**：内存概述与运行峰值页独立请求 summary、trend 和 runs，字节换算为 MiB 并区分合法 0 与 `null`，不把趋势桶重新汇总为概览。`memoryLeakApi.ts` 对问题、趋势及两种报告列表分别维护参数白名单；`useMemoryLeakReports` 将问题与趋势独立加载、取消和重试。内存页面切换应用时，由 `AppLayout.vue` 直接回到目标应用对应入口（概述/运行峰值/泄漏问题/全部报告）并清除原事件与筛选参数，同时由 `router.afterEach` 清空 `memorySource` 会话映射（`jankNavigation.ts` 仅保留对卡顿页的兼容映射，内存分支已被 `AppLayout.vue` 优先分支覆盖）。
- **符号表**：`symbolApi.ts` 提供版本分页（`listVersions`）、文件明细及旧无版本查询（`list`）、联合进度（`versionProgress`）、单文件替换/删除（携带 `expectedRevision`）和 SO 整批提交（不发送应用 `buildId`，完整确认含预期不存在项）。冲突响应元数据保存在 `ApiError.details`，供页面展示摘要并等待用户确认。
- **SDK 远程配置**：已发布快照与本地编辑草稿分离，填入测试预设只修改本地草稿，保存发布（`PUT`）或恢复默认（`DELETE`）后以服务端返回版本刷新页面。

## 类型边界

`src/types/` 下的 15 个类型文件全部手工维护，与后端 JSON 契约同步（当前无 OpenAPI 自动生成）：

| 类型文件 | 覆盖契约 |
|---|---|
| `src/types/auth.ts` | 当前登录用户（`CurrentUser`，含 `platformAdmin`）与登录请求 |
| `src/types/platformUser.ts` | 平台用户状态（`UserStatus`）、公开用户信息（`PlatformUser`）、分页结构（`ManagementPage`）与筛选条件 |
| `src/types/app.ts` | 应用角色、只读应用元数据（含 `packageName`，不含 `appKey`）、创建与部分更新请求 |
| `src/types/appMember.ts` | 应用成员管理记录（`AppMember`，含邮箱、角色、账号状态与加入时间）与筛选条件 |
| `src/types/crash.ts` | Crash 统计、趋势、问题、事件、三态/归组、单份 `CrashStack`（JVM/Native/Retrace）、可选 `rawStack`/`rawFrames` 与筛选 |
| `src/types/crashDiagnostics.ts` | 诊断采集状态/原因、通用分区元数据及线程（含可选 `rawFrames`）/日志/内存/FD/进程结构 |
| `src/types/anr.ts` | ANR 筛选、分页、概述、问题、事件详情、消息调度快照与 Java 还原结构 |
| `src/types/issueTracking.ts` | 正式问题身份（`IssueKey`）、四态枚举、成员候选（`IssueMember`）、全量更新表单（`IssueUpdate`）、快照与审计历史（`IssueTracking`）以及修复核验结构与文案映射（`FixVerification`、`fixLabels`、`fixReasons`） |
| `src/types/jank.ts` | 卡顿总览、趋势、Issue、事件、采样质量（服务端派生期望/已解析/缺失计数）、调用树、堆栈字典、FPS、挂起率（`validRecords` 为有效设备日数）、多维与统一指标趋势 |
| `src/types/memory.ts` | 运行峰值指标枚举、百分位、汇总、趋势、Top 20 运行（`MemoryRuns`）与筛选 |
| `src/types/memoryLeak.ts` | 内存泄漏问题、引用链节点、趋势、报告列表/详情与筛选 |
| `src/types/symbol.ts` | mapping/SO 元数据（含 `uploadSource` 枚举 `'WEB' \| 'BUILD_PLUGIN'` 与可空 `uploadedBy`）、版本覆盖、游标分页、JVM/Native 联合进度及 SO 整批快照/确认/结果 |
| `src/types/sdkConfig.ts` | 6 组 SDK 远程配置参数结构、已发布版本与更新响应 |
| `src/types/queryToken.ts` | 应用 Agent Token 公开元数据、一次性创建响应与分页 |
| `src/types/analysis.ts` | 事件类型枚举（`AnalysisEventType`）、版本 6 单事件分析报告（`AnalysisReport`/`AnalysisResult`）与挂接修复记录（`AnalysisRepairRecord`/`AnalysisRepairResult`） |

说明：Crash/ANR/Jank 事件详情的 `processId` 为可空字符串以兼容历史记录，前端不伪造替代值；应用总览与版本分析的响应接口局部定义于 `HealthOverviewView.vue` 与 `src/views/versionAnalysis.ts`。后端字段变更时需同步核对 API 文档、TypeScript 类型、消费逻辑、测试与知识库。

## 错误模型

`ApiError`（定义于 `http.ts`）保存 `status`、`code`、`message`、`retryable` 与 `details`（存放后端 `errors` 数组，如符号表冲突候选与字段校验明细）。各领域兼容导出别名包括 `CrashApiError`、`JankApiError`、`MemoryApiError` 与 `MemoryLeakApiError`。

| 场景 | 当前行为 |
|---|---|
| 网络不可达 | `NETWORK_ERROR`，提示检查后端是否启动，默认可重试 |
| 401 | 对未中止请求派发 `apm:auth-expired`（除非设置 `skipAuthExpiry`），清理 Session/App Store、取消在途请求并跳转 `/login`（保留安全回跳）；已中止的迟到 401 不触发登出 |
| 分析路径 `APP_NOT_FOUND` 或 `403 FORBIDDEN` | `http.ts` 对未中止的分析读取路径（`crashes`/`anrs`/`janks`/`jank-metrics`/`memory-metrics`/`memory-leaks`/`user-analysis`）派发 `apm:analysis-denied`（携带编码后的 `appId`），由 `App.vue` 卸载当前分析页、清理 `prepareTarget()` 与 `clearMemorySources()` 并提示权限失效 |
| 普通 403 | 保留服务端角色不足提示，管理页与问题处理面板展示只读态或权限刷新提示 |
| 404 | 使用安全兜底文案，不区分资源不存在与无权访问 |
| 409 | `PACKAGE_NAME_CONFLICT` 绑定到包名字段；符号表冲突通过 `ApiError.details` 展示待确认摘要；`ISSUE_TRACKING_CONFLICT` 在问题处理面板保留用户草稿并提示重新加载最新状态；用户与成员管理冲突（`USER_EMAIL_CONFLICT`/`USER_DISABLED`/`APP_MEMBER_CONFLICT`/`SELF_DISABLE_NOT_ALLOWED`/`SELF_MEMBER_OPERATION_NOT_ALLOWED`/`LAST_ACTIVE_OWNER_REQUIRED`）保留当前表单或弹窗并展示服务端原因 |
| 5xx 或 408 | 默认标记 `retryable = true` |
| 非 JSON 错误体 / 非法 JSON 成功体 | 分别回退为 HTTP 状态兜底消息或 `INVALID_RESPONSE` |
| 契约/版本不兼容 | 抛出 `status: 502`、`code: 'PROTOCOL_INVALID'` |
| 主动取消 | 保留 `AbortError`，不按普通失败提示 |

## 查询状态管理

Pinia 仅管理跨页面认证与应用列表（`useSessionStore`、`useAppStore`），不持久化凭据，也不缓存业务分析查询结果；常规筛选存于 URL，单页请求状态由 composable 或页面局部管理：

- **Crash**：`useCrashOverview` 管理统计与趋势，底部 `CrashIssuePanel` 独立请求页码列表；`useCrashIssueEvents` 与 `useCrashPage` 分别管理固定指纹摘要和按事件 ID 去重的上报游标页。Crash 详情页收到 401 或退出时立即中止请求、递增请求令牌并清空详情。
- **ANR**：`src/utils/anrQuery.ts` 维护 ANR 的 URL 筛选（默认最近 24 小时、应用版本、OS、机型、判定来源）、Matrix 来源中文标签（`anrSourceLabel`）以及合法页码与排序恢复（`anrPage`）；概述/列表与双栏详情均以 `AbortController` 与请求代次隔离迟到响应。详情页内嵌的 `AnrPrecursorJankPanel.vue` 仅在切入 `dispatch` 分区时经 `userAnalysis.ts` 的 `queryUserAnalysis` 懒加载前序卡顿列表，展开单条记录时按需调用 `jankApi.event` 并在组件局部按 `eventId` 缓存详情，使用独立的列表/详情 `AbortController` 与请求代次，在切换事件/范围/应用、卸载或父页会话失效时立即中止并清空。
- **卡顿与游标恢复**：`jankQuery.ts` 维护公共/指标筛选默认值（FPS 最近 24 小时；挂起率缺失端点重建 `[todayUtcStart - 6d, todayUtcStart + 1d)`）与白名单。`useJankQuery.ts` 提供独立区域状态与 `createJankCursorQuery`（原样保存不透明游标与首次响应完整小数秒时间窗，仅同组上报续页复用）；收到 `INVALID_CURSOR` 后失效旧游标并暴露显式“重新查询”替换列表；超时/资源错误由 `jankApi` 提示缩小范围且保留其他成功区域。`useJankMetrics.ts` 对挂起率趋势单独设 `limit=500`。
- **内存峰值与泄漏**：`useMemoryMetrics.ts` 将 summary 与 trend 拆分为独立区域，运行列表由 `MemoryRunsPanel.vue` 独立管理并消费 URL `bucketStart`。`memorySource.ts` 仅在内存中为“详情与原列表设备筛选不同”的场景保存最多 32 条随机索引引用，避免把原设备摘要复制到来源参数，跨应用导航完成或失权时由 `clearMemorySources()` 清空。
- **用户分析与身份预填**：详情页 `EventIdentityFields.vue` 点击单个身份时暂存 `IdentityTarget`，内存高值运行/泄漏报告的 `MemoryTimelineButton.vue` 点击时暂存 `MemoryTarget`（设备摘要 + 进程 ID + `historical` 标记），ANR 详情前序卡顿面板 `AnrPrecursorJankPanel.vue` 点击跳转时暂存 `AnrJankTarget`（`kind: 'anr-jank'`、发生时间半开窗 `[fromMs, toMs)`、`deviceId` 与可选 `processId`）。三者均由 `src/api/userAnalysis.ts` 在模块内存中单次消费（`takeTarget(appId)` 禁止跨应用复用，刷新不保留且不写入 URL），该模块同时封装 `queryUserAnalysis` 与 ANR 前序窗口/身份校验辅助函数。`UserAnalysisView.vue` 进入事件详情前仅将非身份筛选写入 `history.state.analysisQuery`，返回同应用时恢复筛选，含身份或时间线视图时不自动放大范围。
- **应用总览与版本分析**：`HealthOverviewView.vue` 维护单次请求的 `AbortController`；`VersionAnalysisView.vue` 通过 `versionAnalysis.ts` 的 `usePanel` 独立管理列表、对比与问题变化三块面板的冻结 URL、取消与重试，并由 `src/utils/versionReturn.ts` 的 `versionOrigin`/`parseVersionOrigin` 仅按白名单标量键序列化与校验版本分析返回上下文（`source=versions` + `v_*`），返回目标始终固定为当前路由 `appId` 对应的 `versions` 页面，不解析任意外部路径并在应用切换时丢弃。
- **符号表进度**：仅存在详情页内存中，按应用、版本、请求代次和 `AbortController` 隔离迟到响应；5 分钟轮询截止计入请求耗时，超时保留最后结果供手动刷新。

## 数据展示约束

- `null` 比例表示不可计算，禁止格式化为 0；合法的数值 0 必须正常显示。
- 页面只展示服务端返回的脱敏数据，不在浏览器尝试恢复敏感原文。
- `dataSource` 只是联调标识，不是权限或数据正确性的证明。
