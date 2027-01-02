# Design

## Context

参见 [proposal.md](proposal.md) 的背景与动机。当前仓库具备以下直接可复用的基础设施与安全约束：

- **ANR 详情页**：[AnrEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/AnrEventDetailView.vue) 在 `dispatch` 分区中渲染 [AnrDispatchTimelinePanel.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/AnrDispatchTimelinePanel.vue)，可获取 `event.metadata.occurredAt`、`event.metadata.anonymousDeviceId`、`event.metadata.processId` 以及可选的 `event.anr.dispatchTimeline?.capturedAt`。
- **用户分析查询 API**：[UserAnalysisController.java](file:///Volumes/工作空间/IdeaProjects/apm-server/backend/src/main/java/com/shanshui/apmserver/useranalysis/internal/UserAnalysisController.java) 仅在 `apm.storage.mode=clickhouse` 时启用，提供 `POST /api/v1/apps/{appId}/user-analysis/query`，支持 `view: "timeline"`、`timeField: "occurredAt"`、毫秒级 `[from, to)`、`types: ["jank"]`、以及请求体中的 `deviceId` / `processId` 精确交集与游标分页。ClickHouse 表 `apm_jank_event` 按 `(project_id, event_time, event_id)` 排序，60 秒窄窗口查询代价极低。
- **卡顿详情 API 与组件**：[jankApi.ts](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/api/jankApi.ts) 的 `jankApi.event(appId, eventId, signal)` 返回 `criticalPath`、`analysis.callTree`、`analysis.sampleSlices`、`analysis.stackDictionary` 等完整证据；[JankCallTree.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/JankCallTree.vue) 与 [JankTimeline.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/JankTimeline.vue) 均已具备独立 props 接口，可直接复用。
- **隐私安全红线**：[06-安全与隐私.md](file:///Volumes/工作空间/IdeaProjects/apm-server/docs/knowledge-base/06-安全与隐私.md) 要求 `anonymousDeviceId` 与 `processId` 不得写入 URL、浏览器持久存储或业务日志；跨页面预填沿用 [userAnalysis.ts](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/api/userAnalysis.ts) 的一次性内存目标 `prepareTarget` / `takeTarget`。

## Goals / Non-Goals

**Goals:**
- 在不修改后端接口、不违反隐私安全边界的前提下，让 ANR 排查者在「消息调度时序图」同屏下方直接看到 ANR 前序卡顿列表，并按需展开调用树/采样时间线堆栈进行根因比对。
- 提供与当前范围一致的一键「在用户分析时间线中查看」入口，无缝承接需要放宽时间窗口或补充其他监控类型（如内存峰值、应用启动）的深度排查。
- 保证请求按需触发、事件/应用/范围切换与会话失效时的彻底取消与状态隔离。

**Non-Goals:**
- 不改动后端 `janks/*` 接口以支持按设备/进程筛选，也不改变卡顿页 URL 筛选契约。
- 不修改 Android SDK 的卡顿或 ANR 采集逻辑（如消息未结束时的提前导出或自动 Looper 卡顿触发）。
- 不在页内重复实现卡顿火焰图、采集信息全量面板或卡顿 AI 分析面板（这些通过「新标签打开完整卡顿详情」访问）。
- 不自动在消息调度时序图画布中强行合并/断言某条卡顿就是某条 Looper 消息（仅通过精确相对时间偏移供人工对照）。

## Decisions

### 1. 数据来源：复用 `POST /user-analysis/query` + 按需 `GET /janks/events/{eventId}`，后端零改动

- **选择**：前序卡顿列表直接调用现有 `POST /api/v1/apps/{appId}/user-analysis/query`（`view: "timeline"`, `timeField: "occurredAt"`, `types: ["jank"]`, `limit: 50`）；用户点击展开某条卡顿记录时，再按需调用 `jankApi.event(appId, eventId, signal)` 获取调用树与采样时间线堆栈。
- **理由**：
  - `POST /user-analysis/query` 已将 `deviceId`、`processId` 放在请求体中，满足不入 URL、不入日志的隐私约束，且 ClickHouse 60 秒窄窗口查询已有完整资源预算保护。
  - 列表项仅拉轻量的摘要（`eventId`, `occurredAt`, `summary`, `processId`），不提前拉取全量采样 JSON，避免一次拉多条大卡顿详情造成带宽和渲染压力。
- **备选方案与取舍**：曾评估在后端 `/api/v1/apps/{appId}/janks/*` 或 `/anrs/*` 新增专用接口；但卡顿页 GET 查询不适合携带设备 ID，且新增专用端点会与现有用户分析 SQL 逻辑重复，违背“优先复用现有模块与查询链路”的仓库原则。

### 2. 时间锚点与窗口：`[anchor - 60s, anchor + 5s)`

- **选择**：锚点 `anchorMs` 优先取有效的 `event.anr.dispatchTimeline?.capturedAt`（有限非负整数），缺失时回退至 `Date.parse(event.metadata.occurredAt)`；查询区间为 `[Math.max(0, anchorMs - 60_000), anchorMs + 5_000)`。展示端明确标注锚点来源（`SDK 采样点` 或 `ANR 发生时间`）以及每条卡顿相对锚点的带符号时间偏移（如 `采样前 4.2s` / `采样后 1.1s`）。
- **理由**：
  - 「消息调度时序图」的 `0s` 基准线即 `dispatchTimeline.capturedAt`，优先对齐它可让用户把 `-4.2s` 的卡顿直接对准时序图 `-4.2s` 的长耗时消息。
  - Android 端卡顿 `.rheajank.zip` 在慢消息**结束**时才记录 `occurredAt` 并导出；若某条导致 ANR 的慢消息在 SIGQUIT 采样后 1～3 秒内结束，保留 `+5s` 右余量可避免漏查这条临界卡顿。

### 3. 身份范围策略：默认「同设备 + 同进程」，可一键切换「同设备」

- **选择**：复用与 [MemoryTimelineButton.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/MemoryTimelineButton.vue) 一致的正则校验（64 位十六进制 `deviceId`、UUID v4 `processId`）。两者皆有效时默认以 `process` 模式（`deviceId + processId` 交集）查询，并提供 `同进程 / 同设备` 切换器；仅 `deviceId` 有效时锁定为 `device` 模式并提示“缺少有效进程 ID，当前按同设备范围查询”；缺少有效 `deviceId` 或有效锚点时禁用查询与跳转并展示说明。
- **理由**：同进程交集能精准隔离 60 秒内进程崩溃重启前的历史卡顿，同时一键切到「同设备」保留了排查“连续卡顿导致上一进程异常后再次 ANR”的灵活性。

### 4. 组件拆分与交互状态管理

- **组件边界**：
  - 新增 `frontend/src/components/AnrPrecursorJankPanel.vue`，由 [AnrEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/AnrEventDetailView.vue) 在 `activeTab === 'dispatch'` 面板内、紧随 `AnrDispatchTimelinePanel` 下方渲染（接收 `appId`、`active`、`eventId`、`occurredAt`、`capturedAt`、`anonymousDeviceId`、`processId`）。
  - 仅在 `active === true` 且尚未为当前 `(appId, eventId, scopeMode)` 加载过时触发列表查询（懒加载）；切离 `dispatch` 分区后再切回不重复发请求；切换 `eventId`、`appId`、切换 `scopeMode` 或触发登出/会话失效（父组件 `authInvalidated` 或卸载）时，立即 `abort()` 列表与详情两个独立的 `AbortController`，并重置列表、游标、已展开项与缓存的卡顿详情。
  - 页内展开单条卡顿记录采用**单选展开或按 `eventId` 局部缓存（切换 ANR 事件即清空）**：展开区域提供「调用树 / 采样时间线」两标签，直接挂载 `<JankCallTree>` 和 `<JankTimeline>`，保留调用树点击「定位」切换到采样时间线高亮对应时间片的联动逻辑；同时提供 `target="_blank" rel="noopener noreferrer"` 的 `<RouterLink>` 跳转 `jank-event-detail`。
- **共享一次性预填扩展**：
  - 在 [userAnalysis.ts](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/api/userAnalysis.ts) 中新增 `AnrJankTarget`（包含 `kind: 'anr-jank'`、`appId`、`fromMs`、`toMs`、`deviceId`、可选 `processId`），扩展 `prepareTarget` / `takeTarget` 联合类型；
  - 在 [UserAnalysisView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/UserAnalysisView.vue) 的 `reset()` 中消费 `AnrJankTarget`：预填 `[fromMs, toMs)`、`timeField: 'occurredAt'`、`deviceId`、可选 `processId`、`types: ['anr', 'jank']`，自动切到 `timeline` 视图并发起查询。原有的 `IdentityTarget`（单字段点击）与 `MemoryTarget`（内存同进程时间线）逻辑完全保持不变。

## Risks / Trade-offs

- **非 ClickHouse 存储模式不可用** → `POST /user-analysis/query` 在 `apm.storage.mode != clickhouse` 时返回 404（且 `code !== 'APP_NOT_FOUND'`）。面板按此精确识别并展示「当前存储模式不支持前序卡顿关联查询」，避免误导为“无卡顿”或未知报错。
- **单条消息持续死锁导致 ANR 时无卡顿记录** → Android 端卡顿产物在消息结束后才导出，进程被系统终止前未结束的消息不会上报卡顿。面板在空态文案中明确解释常见原因（阻塞未结束导出、监控开关/阈值、延迟补报、30 天保留期），引导排查者结合主线程栈与系统 trace 综合判断。
- **单页展示多条卡顿列表时重复请求风险** → 使用请求代次 token + 独立 `AbortController` 隔离列表请求与详情请求，并对当前 ANR 会话内已成功读取的单条卡顿详情做组件局部 Map 缓存（切换事件/应用/会话失效时立即清空），避免反复展开收起重复请求后端。
- **前端路由与现有测试回归风险** → `AnrEventDetailView.vue` 将 `dispatch` 分区的 `AnrDispatchTimelinePanel` 与 `AnrPrecursorJankPanel` 包裹在同一个 `id="anr-detail-panel-dispatch"` 的 `role="tabpanel"` 容器内，保持既有无障碍属性与现有 `AnrEventDetailView.test.ts` 测试契约兼容。
