# Tasks

## 1. 跨模块只读端口与架构边界（`issuetracking` / `platform`）

- [x] 1.1 在 `com.shanshui.apmserver.issuetracking.api` 新增 `IssueTrackingReadPort`、`TrackedIssueKey`、`TrackedAssignee`、`TrackedIssueSummary`，并在 `issuetracking.internal` 实现按应用批量查询当前页正式问题摘要（单次批量查库 + 单次成员解析）与按 `(appId, module, statuses)` 有界查询跟踪键集合（复用 `issue_tracking_app_status_module_idx`，超上限 `20_000` 抛 `422 QUERY_RESOURCE_LIMIT`）；补充单元测试与持久化集成测试验证批量补齐、跨应用隔离、空集合短路与超限拦截。
- [x] 1.2 更新 `ArchitectureBaselineTests.ALLOWED_DEPENDENCIES` 允许 `health` 依赖 `issuetracking`（仅通过 `api` 包）；运行 `bash backend/gradlew -p backend test --tests '*ArchitectureBaselineTests*'` 验证模块依赖白名单与 `internal` 隔离通过。
- [x] 1.3 在 `platform.api.ClickHouseHttpClient` 新增 `ExternalTable` 与支持外部临时表（`multipart/form-data`，包含 `query` 表单字段、结构/格式参数、外部表字节上限及既有 `QueryBudget`）的重载 `executeQuery` 方法；补充单元测试验证多部分报文构造、错误码映射、字节上限与超时取消逻辑。

## 2. 版本对比跨库筛选与状态补齐（`health`）

- [x] 2.1 更新 `backend/src/main/resources/health/version-issues.sql`、`VersionIssues.java` 与 `VersionComparison.java`：在 `FROM classified` 后增加 `WHERE @trackingFilter`（确保不改变 `bFormal/tFormal` 与统计分类），接入 `trackingStatus`（`all` / `unhandled` / `OPEN` / `IN_PROGRESS` / `RESOLVED` / `IGNORED`）参数校验、PG 键集到 ClickHouse 外部表过滤（`all` / 空集合 / `native` 短路处理）及当前页 ≤20 条正式组 `tracking` 批量补齐（`uncomparable` 恒返回 `trackable: false`，PG 异常映射 `503 VERSION_COMPARISON_UNAVAILABLE`、`422` 原样透传），补充成功与失败关键日志。
- [x] 2.2 补充 `health` 单元测试与 ClickHouse/PostgreSQL 集成测试（涵盖 `all` / `unhandled` / 单态筛选、分类计数联动、统计分类保持不变、`uncomparable` 隔离、翻页一致性、非法 `trackingStatus` 返回 `400`、PG 超限返回 `422` 与 PG 不可用返回 `503`），运行对应 Gradle 测试验证全部通过。

## 3. 前端状态展示、筛选与详情返回上下文（`frontend`）

- [x] 3.1 新增 `frontend/src/utils/versionReturn.ts` 实现白名单前缀参数（`source=versions` + `v_*`）的 `versionOrigin` 与 `parseVersionOrigin`（固定回跳至当前应用的 `versions` 路由，忽略非法或外部参数），并补充 `versionReturn.test.ts` 验证编码、还原、缺参回退与非法输入过滤。
- [x] 3.2 更新 `frontend/src/views/versionAnalysis.ts` 与 `VersionAnalysisView.vue`：扩展 `Issue` 类型接入 `tracking`，在问题区新增处理状态筛选（URL 参数 `tracking`，切换时重置问题页码 `ip`），在每条问题主行展示状态徽章、负责人、修复版本摘要及「进入处理」/「查看样本」直达入口（含 `uncomparable` 隔离与空态提示、筛选缩减越界页码提示），并让所有跳转详情链接携带版本返回上下文；更新 `VersionAnalysisView.test.ts` 验证展示、筛选、分页和跳转链接。
- [x] 3.3 更新 `CrashEventDetailView.vue` 与 `AnrEventDetailView.vue`：识别并展示「返回版本分析」按钮，在左侧切换同组上报、调整 Crash 筛选及刷新后持续保留版本返回上下文，切换应用时清除旧上下文；更新 `CrashEventDetailView.test.ts`、`AnrEventDetailView.test.ts` 与路由/导航测试验证从版本对比第 2 页筛选结果进入、切换上报/修改筛选再返回恢复原条件的完整链路。

## 4. 跨端回归与基线检查

- [x] 4.1 运行后端完整测试基线（`bash backend/gradlew -p backend test`），确认架构、单元及可用容器集成测试全部通过。
- [x] 4.2 在 `frontend/` 下运行类型检查、单元测试与生产构建（`npm run type-check`、`npm test`、`npm run build`），确认零类型错误且全部用例通过。
