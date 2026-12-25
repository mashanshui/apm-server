# Tasks

## 1. 修复核验模型与统一判定引擎（`issuetracking`）

- [x] 1.1 在 `com.shanshui.apmserver.issuetracking.api` 新增 `FixVerification`、`FixVerificationSample`、`ResolvedIssueAnchor` 及 `IssueTrackingReadPort.findResolvedAnchors(appId, module, maxKeys)`，并在内部提供共享的 ClickHouse 修复核验判定 SQL 片段构造与单问题/小批量（≤20 条）聚合查询适配器（覆盖 `jvm` 与 `anr` 正式归组、有界 `QueryBudget` 与关键成功/失败日志）；补充单元测试与 ClickHouse 集成测试验证完整真值表（旧构建延迟补报忽略、更高版本码再现、同版本码指定/未指定构建、缺少版本码、事件版本码非法、发生早于解决时间、优先级聚合及跨应用隔离）。
- [x] 1.2 扩展 `IssueTrackingService` 与 `IssueView`：在 PostgreSQL 事务外对 `status = RESOLVED` 的问题执行近 30 天全应用实时修复核验并在 `GET` / `PUT .../tracking` 响应返回 `fixVerification`（非 `RESOLVED` 返回 `NOT_APPLICABLE`，ClickHouse 不可用或未启用时降级为 `UNAVAILABLE` 且不阻塞手动读写）；补充单元与 MockMvc 集成测试验证读写返回、事务解耦、降级语义与权限隔离。

## 2. 版本对比目标窗口核验与筛选（`health`）

- [x] 2.1 更新 `backend/src/main/resources/health/version-issues.sql`、`VersionIssues.java` 与 `VersionComparison.java`：在 `trackingStatus` 中新增 `reoccurred` 与 `needs_verification`（保持 `unhandled` 仍仅含 `OPEN + IN_PROGRESS`），通过 `_resolved_anchors` 外部临时表在 `classified` 之后执行数据库侧过滤、分类计数联动、全局排序与分页，并在 `VersionIssues.fill` 补齐锚点漂移并发校验与 `all` / `RESOLVED` 模式当前页（≤20 条）`RESOLVED` 问题的目标窗口 `fixVerification` 补齐。
- [x] 2.2 补充 `health` 单元测试与 ClickHouse/PostgreSQL 集成测试，验证 `reoccurred` / `needs_verification` 筛选与分类计数联动、统计分类保持不变、目标窗口隔离（不被无关更高版本误触发）、旧构建补报不触发、锚点超限返回 `422`、并发状态或锚点变化返回 `503` 及架构基线测试 `ArchitectureBaselineTests` 通过。

## 3. 前端问题详情面板与版本对比页三态分离（`frontend`）

- [x] 3.1 更新 `frontend/src/types/issueTracking.ts` 与 `frontend/src/components/IssueTrackingPanel.vue`（以及 `CrashEventDetailView.vue` / `AnrEventDetailView.vue` 的路由透传）：分开展示人工状态与修复核验徽章、核验原因、核验窗口、命中统计与已忽略旧构建数，提供「打开命中样本」链接（保留版本对比返回参数），并对有写权限成员在 `REOCCURRED` / `NEEDS_VERIFICATION` 时提供「确认重开（转为待处理）」按钮（复用 `PUT /tracking` 与乐观锁冲突处理，只读角色不展示）；补充 Vitest 组件测试覆盖各种核验状态、样本跳转、确认重开、并发 `409` 与降级 `UNAVAILABLE`。
- [x] 3.2 更新 `frontend/src/views/versionAnalysis.ts` 与 `frontend/src/views/VersionAnalysisView.vue`：在「处理状态」筛选新增「修复后再现（`reoccurred`）」与「修复待核实（`needs_verification`）」，在问题主行将统计分类、人工状态与修复核验提示三者分开展示，命中时提供直达样本链接并保留白名单返回上下文；更新 `VersionAnalysisView.test.ts` 验证新筛选、三态分离展示、样本跳转与无损返回。

## 4. 跨端基线回归与验收核对

- [x] 4.1 运行后端完整测试基线（`bash backend/gradlew -p backend test`），确认 `issuetracking`、`health`、架构基线及容器集成测试全部通过且无回归。
- [x] 4.2 在 `frontend/` 下运行 `npm run type-check`、`npm test`、`npm run build`，确认零类型错误、全部测试通过且生产构建成功。
