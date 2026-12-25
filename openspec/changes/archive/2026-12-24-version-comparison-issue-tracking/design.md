# Design

## Context

详见 [proposal.md](proposal.md)。F01a 已完成 `issuetracking` 模块与 PostgreSQL `V25__issue_tracking.sql`（含主键 `(app_id, module, fingerprint_version, fingerprint)` 及索引 `issue_tracking_app_status_module_idx(app_id, status, module)`）。版本质量对比位于 `health` 模块，[VersionComparison.java](../../../backend/src/main/java/com/shanshui/apmserver/health/internal/VersionComparison.java) 与 [version-issues.sql](../../../backend/src/main/resources/health/version-issues.sql) 目前仅查 ClickHouse 完成全部分类统计、排序与 500 页分页；[ClickHouseHttpClient.java](../../../backend/src/main/java/com/shanshui/apmserver/platform/api/ClickHouseHttpClient.java) 当前仅支持纯文本 SQL POST。前端返回来源已有 [query.ts](../../../frontend/src/utils/query.ts) 的白名单前缀参数范式。

## Goals / Non-Goals

**Goals:**
- 通过 `issuetracking.api` 暴露只读跨模块端口，保持 `health` 与 `issuetracking.internal` 隔离并受 `ArchitectureBaselineTests` 约束。
- 在数据库侧（PG 索引查询 + ClickHouse HTTP 外部表）完成跨库处理状态过滤、分类计数、全局排序和分页，不把全量问题拉入 Java 内存，也不受 ClickHouse 256 KiB `max_query_size` 限制。
- 保证处理状态过滤绝对不改变 ClickHouse 对任何问题的统计分类（`new_in_window` / `resurfaced` / `worsened` / `persistent` / `insufficient`）。
- 实现防刷新、防筛选丢失且不接受任意外部 URL 的版本分析返回上下文。

**Non-Goals:**
- 不新增 PostgreSQL 或 ClickHouse 表结构迁移（直接复用 `V25` 索引）。
- 不做双写同步将 PG 状态复制到 ClickHouse。
- 不在版本对比列表内做行内状态编辑，也不增加负责人筛选。
- 不实现 F01c 修复后再现判定。

## Decisions

### 1. `issuetracking.api` 只读跨模块端口
- **决策**：在 `com.shanshui.apmserver.issuetracking.api` 新增公开类型与端口接口 `IssueTrackingReadPort`：
  - `record TrackedIssueKey(String module, String fingerprintVersion, String fingerprint)`
  - `record TrackedAssignee(UUID userId, String displayName, boolean active, boolean member)`
  - `record TrackedIssueSummary(String status, TrackedAssignee assignee, String fixedAppVersion, Long fixedVersionCode, String fixedBuildId, Instant resolvedAt, Instant updatedAt)`
  - `Map<TrackedIssueKey, TrackedIssueSummary> findSummaries(UUID appId, Collection<TrackedIssueKey> keys)`：仅针对当前页 ≤ 20 条正式组执行一次批量查询 + 一次 `AppMemberLookup.resolve`；空集合直接返回空 Map。
  - `List<TrackedIssueKey> findKeysByStatuses(UUID appId, String module, Set<String> statuses, int maxKeys)`：复用 `issue_tracking_app_status_module_idx(app_id, status, module)` 索引（`module` 为 `"all"` 时不限定模块，仅查 `jvm/anr`），按 `maxKeys + 1` 限流读取；若命中超过 `maxKeys`（默认 `20_000`），抛出 `QueryValidationException("QUERY_RESOURCE_LIMIT", ..., 422)`，绝不静默截断。
- **架构更新**：`ArchitectureBaselineTests.ALLOWED_DEPENDENCIES` 中 `health` 白名单更新为 `Set.of("identity", "issuetracking", "platform")`。
- **备选方案**：在 `health` 直接访问 `issue_tracking` 表。放弃原因：破坏模块化单体边界，无法通过 ArchUnit 门禁，且重复实现成员名称解析。

### 2. ClickHouse 跨库过滤：HTTP External Table + `classified` 后置过滤
- **决策**：
  - 在 `ClickHouseHttpClient` 新增 `record ExternalTable(String name, String structure, String format, byte[] payload)` 与重载 `executeQuery(String query, QueryBudget budget, List<ExternalTable> tables)`：当 `tables` 非空时使用 `multipart/form-data` 提交，URL 携带 `{name}_structure` 和 `{name}_format`（`TabSeparated`），multipart 表单项包含 `query`（避免 URL 过长）以及外部表文件段，沿用同一 `QueryBudget` 限时与响应字节上限，并限制外部表正文总字节上限（如 `4 MiB`）。
  - `trackingStatus` 参数校验白名单：`all`（默认）、`unhandled`、`OPEN`、`IN_PROGRESS`、`RESOLVED`、`IGNORED`；非法值返回 `400 INVALID_VERSION_COMPARISON`。
  - 过滤映射表：
    - `all`：不查 PG 过滤，ClickHouse `@trackingFilter` 为 `1`。
    - `module = native` 且 `trackingStatus != all`：Native 无正式归组，无需查 PG，ClickHouse `@trackingFilter` 为 `0`（直接返回 0 行与全零计数）。
    - `unhandled`：从 PG 拉取 `status IN ('RESOLVED', 'IGNORED')` 的键集；若为空集则 `@trackingFilter` 为 `formal=1`（不传外部表）；若非空则传入外部表 `_tracking_filter(module String, fv String, fp String)`，条件为 `formal=1 AND (module,fv,fp) NOT IN (SELECT module,fv,fp FROM _tracking_filter)`。
    - `OPEN`：从 PG 拉取 `status IN ('IN_PROGRESS', 'RESOLVED', 'IGNORED')` 的键集，其余同 `unhandled`。
    - `IN_PROGRESS` / `RESOLVED` / `IGNORED`：从 PG 拉取对应单态键集；若为空集则 `@trackingFilter` 为 `0`；若非空则传入外部表，条件为 `formal=1 AND (module,fv,fp) IN (SELECT module,fv,fp FROM _tracking_filter)`。
  - **SQL 过滤位置**：在 [version-issues.sql](../../../backend/src/main/resources/health/version-issues.sql#L139-L148) 最终查询的 `FROM classified` 之后增加 `WHERE @trackingFilter`（位于 `countIf(...) OVER ()`、`row_number() OVER (...)` 和 `QUALIFY` 之前，且位于 `candidates` / `classified` 之后）。
- **理由**：
  1. 彻底避开 ClickHouse 默认 256 KiB `max_query_size` 限制（内联 SQL `IN` 在 ~2,500 条指纹即失败，外部表可轻松支持 20,000 条）。
  2. `bFormal/bTotal`、`tFormal/tTotal`、`evidence`、`intervals` 和 `classified` 全部按全量模块事实计算，筛选状态不会扭曲任何统计分类。
  3. 仅在 ClickHouse 侧保留 100% 精确的分类计数、全局排序和 500 页分页。
- **故障语义**：PG 查询出现非 `QueryValidationException` 异常时捕获并映射为 `503 VERSION_COMPARISON_UNAVAILABLE`（`retryable=true`）；`422 QUERY_RESOURCE_LIMIT` 透传给前端明确提示范围超限。

### 3. 响应契约扩展（`GET /api/v1/apps/{appId}/versions/compare/issues`）
- `items[]` 每项新增 `tracking` 对象：
  - 正式组（`formal`）：`{ trackable: true, tracked: boolean, status: "OPEN"|"IN_PROGRESS"|"RESOLVED"|"IGNORED", assignee: { userId, displayName, active, member } | null, fixedAppVersion, fixedVersionCode, fixedBuildId, resolvedAt, updatedAt }`。
  - 不可跨版本组（`category == "uncomparable"`）：`{ trackable: false }`。
- 响应顶层可保留原字段（`items`、`counts`、`total`、`uncomparableEvents`、`page`、`pageSize`、`historyFrom`、`historyTo`、`rules`、`generatedAt`），向后兼容现有调用方。

### 4. 前端状态展示、筛选与白名单返回上下文
- **版本对比页（[VersionAnalysisView.vue](../../../frontend/src/views/VersionAnalysisView.vue)）**：
  - 在问题筛选栏新增处理状态选择（URL 参数使用 `tracking`，避免与已有异期草稿参数 `ts` 冲突），提供快捷按钮/下拉：`全部`（空）、`未处理`（`unhandled`）、`待处理`（`OPEN`）、`处理中`（`IN_PROGRESS`）、`已解决`（`RESOLVED`）、`已忽略`（`IGNORED`）；修改 `tracking` 时按既有 `filter(...)` 规则重置问题页码 `ip` 回第 1 页，不重查列表与双版趋势。
  - 每条问题主行直接展示：
    - 正式组：处理状态徽章、负责人（有则显示姓名，已退出/禁用补充弱化标注；无则「未分配」）、已填修复版本摘要（若有），以及主操作链接「进入处理」（跳转目标侧 `*-issue-events` 并携带 `eventId = issue.target.eventId` 与版本返回参数）。
    - 不可比组：标记「不可跨版本跟踪」，主操作链接「查看样本」（跳转目标侧 `*-event-detail` 并携带版本返回参数），绝不展示其他版本的处理记录。
  - 展开 `<details>` 后的基准/目标侧「上报样本」与「同组上报」链接同样携带相同版本返回参数。
- **白名单返回上下文（`frontend/src/utils/versionReturn.ts`）**：
  - 提供 `versionOrigin(query)` 与 `parseVersionOrigin(query)`：
    - 仅提取并序列化白名单键（`start, end, search, lp, ls, lo, base, target, baseFrom, baseTo, targetFrom, targetTo, separate, at, metric, trend, module, category, tracking, ip, is, io`）为 `source=versions` + `v_<key>`。
    - `parseVersionOrigin(query)` 仅在 `query.source === 'versions'` 且具备有效 `v_base / v_target / v_baseFrom / v_baseTo / v_targetFrom / v_targetTo` 时返回 `{ name: 'versions', params: { appId }, query: restored }`，彻底杜绝任意重定向或外部路径注入。
  - 在 [CrashEventDetailView.vue](../../../frontend/src/views/CrashEventDetailView.vue) 与 [AnrEventDetailView.vue](../../../frontend/src/views/AnrEventDetailView.vue) 中：
    - 切换上报（`selectEvent` / `select`）与调整 Crash 筛选（`applyFilters`）时持续透传 `versionSource` 查询参数。
    - 当 `versionBack` 存在时，顶部返回区域优先展示「返回版本分析」链接（指向固定 `versions` 路由与当前 `appId`）；离开到其他应用时由应用切换器自然丢弃参数。

## Risks / Trade-offs

- **[Risk] ClickHouse 外部表与多部分请求格式若拼接有误，可能导致解析失败或边界转义问题** → Mitigation：使用纯 ASCII 随机 boundary、明确 `Content-Type: multipart/form-data; boundary=...`，TSV 行中的 `module`、`fv`、`fp` 均为 PG 约束校验过的安全字母/数字/连字符，无制表符或换行；在 Docker 可用时用真实 ClickHouse Testcontainers 验证外部表 `IN` / `NOT IN` 查询与大键集场景。
- **[Risk] 列表过滤后当前页码超出新总页数（例如在第 2 页解决完最后一条未处理问题后返回第 2 页）** → Mitigation：后端维持现有越界返回空 `items` + 真实 `total` 的语义；前端在 `issues.total > 0 && !issues.items.length && issues.page > 1` 时展示明确提示并提供一键回到末页/第 1 页按钮。
- **[Risk] `VersionAnalysisView.vue` URL 参数增多，参数冲突或过长** → Mitigation：明确规避已有参数名（选用 `tracking` 而非 `ts`），返回上下文仅携带非空白名单键，单个 URL 远低于浏览器长度限制。

## Migration Plan

1. 无需数据库迁移（直接复用 F01a `V25__issue_tracking.sql` 的 `issue_tracking_app_status_module_idx` 索引）。
2. 接口完全向后兼容：未传 `trackingStatus` 时默认 `all`，仅在响应 `items[]` 中新增 `tracking` 字段；回滚只需回退应用部署包，无数据迁移回退成本。
