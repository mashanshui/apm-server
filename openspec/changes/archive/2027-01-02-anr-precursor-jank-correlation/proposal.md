# Proposal

## Why

当前 ANR 详情页的「消息调度时序图」可以展示采样前 30 秒内的长耗时消息、短消息组和无调度间隔，但不包含这些历史消息的调用栈；对于由连续卡顿叠加引发的 ANR，仅凭主线程最终栈与消息耗时往往难以确认真实根因。通过在同一现场直接关联该设备/进程在 ANR 前 60 秒窗口内上报的卡顿个例及其调用栈，并支持一键跳转用户分析时间线继续扩展排查，可以显著缩短 ANR 根因定位链路，同时复用现有查询与安全边界，无需在卡顿页引入高成本的新设备查询体系。

## What Changes

- 在 ANR 详情页的「消息调度时序图」分区下方新增「ANR 前 60 秒卡顿个例」关联面板，切换到该分区时按需查询，不阻塞 ANR 详情首屏加载。
- 以 `anr.dispatchTimeline.capturedAt`（缺省回退至 `metadata.occurredAt`）为锚点，复用 `POST /api/v1/apps/{appId}/user-analysis/query` 查询 `[anchor - 60s, anchor + 5s)` 窗口内按发生时间升序排列的卡顿记录，默认采用「同设备 + 同进程（`deviceId + processId`）」交集并支持一键切换为「同设备」（历史事件缺失有效 `processId` 时自动退化为同设备并注明）。
- 列表展示每条卡顿相对锚点的时间偏移、场景和精确消息耗时，支持游标分页加载更多；点击单条卡顿按需请求 `GET /api/v1/apps/{appId}/janks/events/{eventId}`，在页内展开关键路径、精确耗时/采样覆盖率，并复用现有调用树（`JankCallTree`）和采样时间线堆栈（`JankTimeline`），同时提供「新标签打开完整卡顿详情」链接。
- 面板提供「在用户分析时间线中查看」快捷入口，扩展一次性内存预填机制（`userAnalysis.ts` 与 `UserAnalysisView.vue`），带入同一应用、当前身份范围、`[anchor - 60s, anchor + 5s)` 发生时间窗口、时间线视图以及默认勾选的 `anr` 与 `jank` 两类记录，身份不写入 URL、本地存储或日志。
- 明确区分存储模式不支持（非 ClickHouse 404）、身份不足、查询失败可重试与查询成功无命中，并在无命中时说明常见采集边界（单条消息阻塞未结束导出、监控开关/阈值、延迟补报、保留期等）；切换 ANR 事件、切换范围、切换应用或会话失效时立即取消在途请求并清空已加载结果。

## Capabilities

### New Capabilities

（无新增顶层能力，本次变更扩展既有 ANR 前端诊断与用户分析时间线能力。）

### Modified Capabilities

- `anr-monitoring-frontend`: 在 ANR 详情页「消息调度时序图」分区下方增加 ANR 前 60 秒（含后 5 秒临界余量）卡顿个例关联列表、同进程/同设备范围切换、页内按需展开卡顿调用树与采样时间线堆栈、新标签直达完整卡顿详情，以及受控空态/错误/会话失效清理行为。
- `user-analysis`: 新增从 ANR 详情定向跳转前序卡顿时间线的一次性内存预填能力（携带当前身份范围、`[anchor - 60s, anchor + 5s)` 发生时间窗口及默认 `anr` + `jank` 类型勾选，身份不写入 URL、持久存储或日志）。

## Impact

- **前端（`frontend/`）**：
  - [AnrEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/AnrEventDetailView.vue) 及新增的 ANR 前序卡顿关联面板组件；
  - [userAnalysis.ts](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/api/userAnalysis.ts) 与 [UserAnalysisView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/UserAnalysisView.vue)（新增 ANR 前序卡顿一次性预填目标类型与消费逻辑）；
  - 复用现有 [JankCallTree.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/JankCallTree.vue)、[JankTimeline.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/JankTimeline.vue) 与 [jankApi.ts](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/api/jankApi.ts)；
  - 补充前端 Vitest 组件测试与类型检查。
- **后端（`backend/`）与 Android SDK（`android/`）**：
  - 无需改动。直接复用现有 `POST /api/v1/apps/{appId}/user-analysis/query` 与 `GET /api/v1/apps/{appId}/janks/events/{eventId}` 契约及现有隐私、权限与资源预算控制。
