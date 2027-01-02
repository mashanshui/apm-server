# Tasks

## 1. 用户分析定向预填与查询封装

- [x] 1.1 在 `frontend/src/api/userAnalysis.ts` 中新增 ANR 前序卡顿一次性内存目标 `AnrJankTarget`（携带 `kind: 'anr-jank'`、`appId`、`fromMs`、`toMs`、`deviceId`、可选 `processId`），封装可复用的用户分析查询与 ANR 前序卡顿时间窗/锚点计算辅助逻辑（优先 `capturedAt` 回退 `occurredAt`、`[max(0, anchor - 60s), anchor + 5s)`、设备摘要与 UUID v4 进程 ID 校验），并在 `UserAnalysisView.vue` 的 `reset()` 中支持消费 `AnrJankTarget`（自动切至时间线视图、预填 `occurredAt` 窗口、当前身份与 `['anr', 'jank']` 类型，不写入 URL 或本地存储）；通过补充并运行 `npm --prefix frontend run test -- src/views/UserAnalysisView.test.ts` 验证同进程跳转、同设备跳转、取消跳转撤销以及跨应用隔离行为。

## 2. ANR 前 60 秒卡顿个例面板组件

- [x] 2.1 新增 `frontend/src/components/AnrPrecursorJankPanel.vue`，实现按需查询 `[anchor - 60s, anchor + 5s)` 内的卡顿个例列表（复用 `POST /api/v1/apps/{appId}/user-analysis/query`，`view: 'timeline'`、`timeField: 'occurredAt'`、`types: ['jank']`），支持默认「同进程」与「同设备」范围切换（缺失有效 `processId` 时自动退化为同设备并说明，缺失有效 `deviceId` 或锚点时提示身份不足且不发请求）、相对锚点偏移展示、游标「加载更多」按 `eventId` 去重与续页失败重试，以及「在用户分析时间线中查看」一次性内存跳转；编写 `frontend/src/components/AnrPrecursorJankPanel.test.ts` 并运行 `npm --prefix frontend run test -- src/components/AnrPrecursorJankPanel.test.ts` 验证上述列表、范围切换、降级与跳转行为。
- [x] 2.2 在 `AnrPrecursorJankPanel.vue` 中实现单条卡顿按需展开堆栈（调用 `jankApi.event`，组件局部按 `eventId` 缓存详情，展示关键路径、精确消息耗时、采样覆盖率，并复用 `JankCallTree` 与 `JankTimeline` 保持调用树「定位」到采样时间片联动）及「新标签打开完整卡顿详情」链接；补齐存储模式不支持（非 `APP_NOT_FOUND` 404）、查询失败可重试、查询成功无命中的采集边界提示，以及切换事件/范围/应用或卸载时的 `AbortController` 取消与状态清理，通过扩展 `AnrPrecursorJankPanel.test.ts` 并运行 `npm --prefix frontend run test -- src/components/AnrPrecursorJankPanel.test.ts` 验证。

## 3. 集成至 ANR 详情页并完成端到端验证

- [x] 3.1 在 `frontend/src/views/AnrEventDetailView.vue` 的 `dispatch` 分区面板（`id="anr-detail-panel-dispatch"`）内、紧随 `AnrDispatchTimelinePanel` 下方挂载 `AnrPrecursorJankPanel`，确保仅在 `activeTab === 'dispatch'` 时按需加载，并在 `eventId` 变更、`appId` 变更或 `authInvalidated` 会话失效时立即清理前序卡顿数据与在途请求；扩展 `frontend/src/views/AnrEventDetailView.test.ts` 并运行 `npm --prefix frontend run test -- src/views/AnrEventDetailView.test.ts` 验证默认主线程页不触发前序卡顿请求、切到时序图触发加载、切换事件与会话失效清空结果。
- [x] 3.2 运行前端全量自动化回归与生产构建（`npm --prefix frontend run test && npm --prefix frontend run typecheck && npm --prefix frontend run build`），确认零报错且现有 ANR、卡顿与用户分析用例全部通过。

## Workflow follow-up

- 完成实施与验证后，使用 `/openspec-verify-change` 核对实现与规范一致性。
- 验收通过后归档本次变更，并由归档生命周期自动执行 `$knowledge-sync` 同步知识库与配套文档。
