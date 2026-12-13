# API、数据模型与状态管理

## 当前调用的查询 API

认证和应用管理接口：

```http
GET   /api/v1/session
POST  /api/v1/auth/login
POST  /api/v1/auth/logout
GET   /api/v1/apps?query=
POST  /api/v1/apps
GET   /api/v1/apps/{appId}
PATCH /api/v1/apps/{appId}
GET   /api/v1/apps/{appId}/ingest-credential
POST  /api/v1/apps/{appId}/query-tokens
GET   /api/v1/apps/{appId}/query-tokens?page=0&size=20
DELETE /api/v1/apps/{appId}/query-tokens/{tokenId}
```

```http
GET /api/v1/apps/{appId}/crashes/overview
GET /api/v1/apps/{appId}/crashes/trend?interval=hour|day
GET /api/v1/apps/{appId}/crashes/issues
GET /api/v1/apps/{appId}/crashes/issues/{fingerprint}/events
GET /api/v1/apps/{appId}/crashes/events/{eventId}
```

卡顿页面已接入以下服务端接口：

```http
GET /api/v1/apps/{appId}/janks/overview
GET /api/v1/apps/{appId}/janks/trend?interval=hour|day
GET /api/v1/apps/{appId}/janks/issues
GET /api/v1/apps/{appId}/janks/issues/{fingerprint}/events
GET /api/v1/apps/{appId}/janks/events/{eventId}
GET /api/v1/apps/{appId}/jank-metrics/fps
GET /api/v1/apps/{appId}/jank-metrics/suspension-rate
GET /api/v1/apps/{appId}/jank-metrics/trend?metric=fps|suspension_rate&interval=hour|day
GET /api/v1/apps/{appId}/jank-metrics/dimensions?metric=fps&dimension=scene
```

内存指标页面只消费以下两个查询端点：

```http
GET /api/v1/apps/{appId}/memory-metrics/summary
GET /api/v1/apps/{appId}/memory-metrics/trend?metric=pss|vss|java_heap&interval=hour|day
```

内存异常报告页面消费：

```http
GET /api/v1/apps/{appId}/memory-leaks/issues
GET /api/v1/apps/{appId}/memory-leaks/trend?interval=5m|hour|day
GET /api/v1/apps/{appId}/memory-leaks/reports
GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports
GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId}
```

`memoryLeakApi.ts` 对问题、趋势及两种报告列表分别维护查询参数白名单；`useMemoryLeakReports` 将问题与趋势请求独立加载、取消和重试，避免趋势失败覆盖列表结果。报告详情读取单份报告，复用事件身份组件展示返回的三个 ID。筛选进入 URL，应用切换沿用 `jankNavigation` 的路由状态保留逻辑。正式字段、统计口径和错误语义见[内存泄漏报告 API](../../../docs/api/memory-leak-reports-api.md)。

内存指标的 summary/trend 两个端点都支持 `from`、`to`、`appVersion`、`osVersion`、`deviceModel`、`processName`、`scene`、`foreground`；其中 `scene` 是采样时当前应用的 Activity 名称。趋势额外使用 `metric` 和 `interval`。服务端响应的三个指标各自包含 `runCount`、平均值和 P50/P90/P95/P99，单位为字节，缺失指标不计入对应统计。前端只在展示层换算 MiB，不把趋势桶重新汇总成概览。

已发布契约、统计公式和服务端限制以[服务端 API 文档](../../../docs/api/README.md)、[Crash API 文档](../../../docs/api/crash-api.md)、[卡顿服务端 API](../../../docs/api/jank-server-api.md)及[平台查询与 Dashboard](../../../docs/knowledge-base/05-查询与Dashboard.md)为准；本页只记录前端消费方式。

符号表使用 `src/api/symbolApi.ts` 调用 `/api/v1/apps/{appId}/symbols` 的列表、multipart 首次上传、`expectedRevision` 替换/删除及应用版本本轮进度接口。`http.ts` 对 `FormData` 不设置 JSON `Content-Type`，继续携带同源 Session/CSRF；`ApiError.details` 保存冲突响应的当前元数据，页面据此展示摘要并等待明确确认。Crash 详情只包含单份 stack、当前三态、归组和实际来源；API 明确拒绝旧双份字段、旧状态与无来源的成功响应，不作转换。SO 使用 native-batches 接口，完整确认包含每个预期身份/修订号或不存在项；SO 请求不发送应用 buildId，SO 和旧无版本登记不查询 JVM 进度。 认证失效立即取消列表、上传与进度请求并丢弃迟到响应，清空可见状态；重新认证后可重新加载。

Crash 详情另有独立 `diagnostics` 对象或 null；`src/types/crashDiagnostics.ts` 和 `src/api/crashDiagnostics.ts` 校验分区、Java 字符串 ID、Native 系统 TID、空帧、独立状态及 raw_frames/retrace_text。Native 主栈仅接受 native_stack，按模块引用、位宽、精确地址、逐帧状态、实际来源及主栈计数联合校验；未知状态/格式或损坏结构显示协议错误，不把旧响应猜成空现场，零值保留。主 stack 和版本 3 分析证据不嵌入诊断。

## 请求约定

- API 基地址来自 `VITE_API_BASE_URL`，未配置时使用当前站点相对路径。
- 应用 ID、指纹和事件 ID 等路径段统一使用 `encodeURIComponent`。
- 所有请求发送 `Accept: application/json`。
- 默认 `credentials: include` 携带同源 Session Cookie。
- `POST`/`PATCH` 等状态变更请求从 `XSRF-TOKEN` Cookie 读取 Token，并发送 `X-XSRF-TOKEN`；登录、退出和应用写请求不绕过 CSRF。
- Crash 与卡顿请求只在 URL 路径绑定当前应用，不发送 `X-App-Id` 或 `X-User-App-Ids`。
- 前端绝不发送 Android 上报使用的 `X-App-Key`。
- `App` 和 Pinia 应用 Store 只包含只读 `packageName`，不包含 `appKey`；独立凭据响应只由设置页局部状态消费。
- `queryTokenApi.ts` 只使用 Session/CSRF 管理 Token；创建返回的完整值只由 `QueryTokenPanel.vue` 局部状态消费，不进入 Pinia、URL 或 Web Storage。创建失败不自动重试，应用切换与 401 时取消请求并丢弃迟到结果。正式契约见[查询 Token API](../../../docs/api/query-token-api.md)。
- 创建请求类型为可选 `name`、可选 `description` 和必填 `packageName`；空名称/描述由服务端分别默认到包名/null。
- 空字符串、`undefined` 和 `null` 不进入查询参数。
- Crash 查询参数集中在 `crashApi.ts`；卡顿公共参数与指标参数分别由 `jankApi.ts` 的白名单构造器维护，指标请求不接受指纹或游标。
- 内存查询参数由 `memoryApi.ts` 和 `memoryQuery.ts` 的白名单共同维护；只允许 PSS/VSS/Java 堆、小时/日、前后台和已发布筛选，不接受 FD、32/64 位或多维下钻参数。

## 类型边界

`src/types/crash.ts` 定义 Crash 契约；`src/types/jank.ts` 定义卡顿总览、趋势、Issue、事件、采样片段、调用树、堆栈字典、FPS、挂起率、多维、统一指标趋势和筛选类型；`src/types/symbol.ts` 定义 mapping/SO 元数据、游标列表、版本本轮进度和 SO 整批快照/确认/结果类型。Crash/Jank 事件详情的 `processId` 为可空字符串，用于兼容迁移前历史记录；前端不生成替代值。卡顿详情采样质量只使用服务端派生的 `expectedSampleCount`、`parsedSampleCount` 和 `missingSampleCount`，不保留 attempted/successful/dropped。统一趋势点只填充当前指标对应的 FPS 或秒/小时前台时长字段；挂起率点的 `validRecords` 表示有效设备日数。后端响应字段变化时，应在同一改动中：

1. 核对后端 API 文档和 JSON 语义。
2. 更新 TypeScript 类型。
3. 更新 API 客户端或页面消费逻辑。
4. 补充或调整测试。
5. 同步本知识库中受影响的主题页。

当前类型是手工维护，并非由 OpenAPI 自动生成；仓库当前也没有已发布 OpenAPI 契约。因此不能只改类型而不做运行时验证。

## 错误模型

`ApiError` 保存 HTTP 状态、服务端错误码、用户可读消息和是否建议重试；`CrashApiError`、`JankApiError` 是兼容导出别名。

| 场景 | 当前行为 |
|---|---|
| 网络不可达 | `NETWORK_ERROR`，提示检查后端是否启动，可重试 |
| 404 | 使用安全兜底文案，不区分不存在和无权访问 |
| 401 | 归一为会话过期事件；清理 Session/App Store 并跳转 `/login`，保留站内回跳 |
| 403 | 保留服务端角色不足提示，应用设置页显示只读 |
| 409 | `PACKAGE_NAME_CONFLICT` 绑定到包名字段 |
| 5xx 或 408 | 默认标记为可重试 |
| 非 JSON 错误体 | 使用 HTTP 状态生成兜底消息 |
| 成功响应不是有效 JSON | `INVALID_RESPONSE` |
| 主动取消 | 保留 `AbortError`，不显示为普通失败 |

## 查询状态管理

Pinia 只管理跨页面的认证和应用状态；路由查询参数保存可分享的 Crash/卡顿筛选状态，composable 保存单页请求状态：

- `useSessionStore` 管理用户、初始化、登录、退出、401 过期清理，不持久化密码、Session 或 Token。
- `useAppStore` 管理应用列表、搜索、当前应用、创建、更新和会话失效清理。

- `useCrashOverview` 管理总览、趋势、问题排行和问题分页。
- `useCrashIssueEvents` 管理某一指纹的事件列表和事件分页。
- Crash 详情页直接管理单事件请求状态；收到 401 会话失效事件或有效会话退出时立即中止请求、递增请求令牌并清除详情，拒绝迟到响应。页面仍挂载时禁止重新加载，建立新会话后重新请求。
- `jankQuery.ts` 维护卡顿公共/指标筛选的最近 24 小时默认值、白名单和 URL 往返；切换到挂起率时强制 `day`、清空 `scene`，并把 `scene` 维度回退到 `deviceModel`。
- `useJankQuery.ts` 提供独立区域的加载/错误/数据状态、`AbortController`、请求令牌和游标按稳定键去重；`useJankIssues.ts`、`useJankIssueEvents.ts` 和 `useJankMetrics.ts` 分别组合问题、Issue 和指标页面请求。
- `useMemoryMetrics.ts` 将 summary 与 trend 分成两个请求区域，各自维护加载/错误/重试和 `AbortController`；旧响应按查询令牌丢弃。`MemoryMetricsView.vue` 将时间和筛选保存到 URL，百分位切换只改变显示列，不触发重新聚合。

当前不把 Crash 或卡顿查询结果写入全局 Store；如果未来需要跨页面缓存、预取或失效策略，再评估专用请求缓存库。

详情页通过 `EventIdentityFields.vue` 消费三个身份字段。组件复制完整原值，不修改大小写、不截断剪贴板内容；空值显示统一占位并禁用按钮，剪贴板拒绝只显示失败反馈。点击有效 ID 时，`api/userAnalysis.ts` 在内存中暂存应用、发生时间与选中字段，目标应用仅消费一次。刷新不恢复身份，身份不写到 URL。

`UserAnalysisView.vue` 默认查询最近七天上报时间的六类事件，按需加入 FPS、前台挂起和内存峰值。切换视图或提交新条件时重置游标，续页沿用已提交条件。缺少身份时不发时间线请求。按设备和启动组合合并各页记录，保留收起状态。切换应用取消旧请求，丢弃迟到结果并恢复默认列表。

凭据响应受服务端 `no-store, private` 保护。前端不把完整 Key 写入 Pinia、URL、路由 state、`localStorage`、`sessionStorage`、日志或错误对象；会话失效事件会立即清理设置页局部 Key。

## 数据展示约束

- `null` 比例表示不可计算，不能格式化为 0。
- 合法的数值 0 必须正常显示。
- 页面只展示服务端返回的脱敏数据，不在浏览器尝试恢复敏感原文。
- `dataSource` 只是联调标识，不是权限或数据正确性的证明。

## 分析任务与报告类型

AnalysisTask 仅任务/事件/证据元数据，含 evidenceSchemaVersion；Worker 仅应用身份。新报告版本 4 绑定 evidenceId/runId，repair/verification/sourceRefs 均标明宿主自报，currentCheck 只核对提交时引用位置。snapshotId、修改前后摘要和 workspaceUnchanged 仅供版本 3 历史展示。analysis-builds 客户端与类型已删除，详见 [本地分析](local-analysis.md)。

## 登录后 CSRF 衔接

统一 HTTP 客户端每次写请求读取当前 XSRF-TOKEN Cookie；登录成功下发新 Cookie 后，首次编辑应用直接使用新值，不缓存登录前 Token，不增加 Pinia 或 Web Storage 的凭据状态。authApi.test.ts 使用真实客户端及 Session Store，模拟登录响应更新 Cookie，验证随后的 PATCH 请求头和凭据不持久化；真实后端行为见[后端测试](../../../backend/docs/knowledge-base/06-测试与质量保障.md#按能力查证据)。

## 应用 PATCH 类型

AppUpdateRequest 使用 name?: string、description?: string | null，appApi.update 原样序列化输入，不为省略字段补空；null 明确清空描述。AppSettingsView 保留完整表单提交，显示/编辑的值来自当前应用，不增加 Token 状态。appApi.test.ts 覆盖字段遗漏、null/空串、空对象和完整表单，原设置页保存回归仍通过。契约见[部分更新](../../../docs/api/app-api.md#应用部分更新)。

## 卡顿游标与预算错误

createJankCursorQuery 原样保存不透明游标，以及首次响应 from/to 的完整小数秒；两个 Jank composable 续页沿用响应时间窗。应用/筛选切换从第一页清空状态，取消信号和请求代次隔离旧响应。INVALID_CURSOR 使旧游标失效并暴露显式恢复；重新查询替换列表，不自动追加第一页。超时/资源错误由 jankApi 提示缩小范围，其他成功区域保留。时间窗与游标只存在内存，不新增凭据持久化。

Crash API 解析验证三态/归组、单份 stack 及成功实际来源；Issue temporary 必须带 buildId，事件摘要和详情的 buildId 保持非空；mapping 上传的默认范围不改变事件查询契约。前端不转换旧详情；分析列表和 Run 校验仅接受证据 3/报告 4，不渲染旧报告。符号表进度仅存在页面内存，以请求代次、symbolId 和 AbortController 隔离旧应用/文件响应；五分钟截止计入请求耗时，超时取消在途请求并保留最后结果供手动刷新。同时只跟踪一个有版本文件，mapping 显示 JVM 计数，SO 显示同版本 Native 状态更新及失败单元次数，旧无版本登记不轮询。类型切换清空文件、模块目标和全部冲突快照，SO API 不发送应用 buildId，完整确认包含预期不存在项，状态更新次数不作为完成事件数。
