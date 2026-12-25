# Design

## Context

详见 [proposal.md](proposal.md)。F01a 已在 PostgreSQL `V25__issue_tracking.sql` 中落地 `issue_tracking` 表（含 `status`、`fixed_app_version`、`fixed_version_code > 0`、`fixed_build_id <> ''` 及 `resolved_at` 与 `status = 'RESOLVED'` 一致性约束）；F01b 已在 `platform.api.ClickHouseHttpClient` 落地 `multipart/form-data` 外部临时表查询，并在 `health` 与 `issuetracking.api` 间建立了跨库只读端口与 `classified` 后置过滤通道。本设计完全复用现有表结构与模块依赖白名单（`issuetracking -> identity, platform`、`health -> identity, issuetracking, platform`），不新增数据库迁移。

## Goals / Non-Goals

**Goals:**
- 建立一套单一权威的修复后再现判定口径（`REOCCURRED > NEEDS_VERIFICATION > NO_REOCCURRENCE`），保证问题详情页（近 30 天全应用正式事件）与版本对比页（目标版本窗口正式事件）判定逻辑完全一致。
- 全部事件扫描、过滤与聚合下推到 ClickHouse 执行，Java 侧仅处理单行或当前页（≤ 20 行）聚合结果。
- 保证问题详情页 PostgreSQL 事务不因 ClickHouse HTTP 查询被拉长，且 ClickHouse 不可用时详情页手动状态读写可安全降级。
- 保持版本对比的统计分类不变性、分类计数联动、并发状态/锚点漂移校验及白名单返回上下文。

**Non-Goals:**
- 不新增 PostgreSQL 或 ClickHouse 迁移表。
- 不引入后台定时任务、消息队列或将核验状态回写持久化到 PostgreSQL。
- 不实现自动重开（始终由有写权限成员显式操作）。
- 不修改 Crash/ANR 问题列表页或实现 F02 关注列表与告警。

## Decisions

### 1. 统一修复核验数据模型与判定真值表（`issuetracking.api` + `issuetracking.internal`）
- **决策**：在 `issuetracking.api` 定义公开值对象（供详情接口与 `health` 复用）：
  - `FixVerificationStatus`：`NOT_APPLICABLE`、`NO_REOCCURRENCE`、`NEEDS_VERIFICATION`、`REOCCURRED`、`UNAVAILABLE`
  - `FixVerificationSample(String eventId, String appVersion, Long versionCode, String buildId, Instant occurredAt)`
  - `FixVerification(String status, List<String> reasons, long matchedEvents, long affectedDevices, long ignoredOlderEvents, Instant firstMatchedAt, Instant lastMatchedAt, FixVerificationSample sample, Instant windowFrom, Instant windowTo)`
  - 原因码白名单：
    - 再现类：`HIGHER_VERSION_CODE`、`MATCHED_FIX_BUILD`、`MATCHED_FIX_VERSION_CODE`
    - 待核实类：`MISSING_FIX_VERSION_CODE`、`INVALID_EVENT_VERSION_CODE`、`OCCURRED_BEFORE_RESOLVED`、`DIFFERENT_BUILD_SAME_VERSION_CODE`
    - 不可用类：`STORE_UNAVAILABLE`
- **判定逻辑（SQL 与 Java 共用相同规则）**：
  - 仅在 `status = 'RESOLVED'` 时执行核验；否则返回 `NOT_APPLICABLE`。
  - 锚点缺失（`fixedVersionCode == null`）：固定归为 `NEEDS_VERIFICATION`，原因含 `MISSING_FIX_VERSION_CODE`；若窗口内存在 `occurredAt >= resolvedAt` 的正式命中，附带命中次数、影响设备数与最新代表样本，便于负责人直接核对。
  - 锚点完整（`fixedVersionCode > 0`）：对每条正式事件 `e`：
    1. `e.versionCode <= 0` → `AMBIGUOUS(INVALID_EVENT_VERSION_CODE)`
    2. `e.versionCode < fixedVersionCode` → `OLD_BUILD`（忽略，计入 `ignoredOlderEvents`）
    3. `e.versionCode > fixedVersionCode`：
       - `e.occurredAt >= resolvedAt` → `REOCCURRED(HIGHER_VERSION_CODE)`
       - `e.occurredAt < resolvedAt` → `AMBIGUOUS(OCCURRED_BEFORE_RESOLVED)`
    4. `e.versionCode == fixedVersionCode`：
       - 指定了 `fixedBuildId`：
         - `e.buildId == fixedBuildId` 且 `e.occurredAt >= resolvedAt` → `REOCCURRED(MATCHED_FIX_BUILD)`
         - `e.buildId == fixedBuildId` 且 `e.occurredAt < resolvedAt` → `AMBIGUOUS(OCCURRED_BEFORE_RESOLVED)`
         - `e.buildId != fixedBuildId` 且 `e.occurredAt >= resolvedAt` → `AMBIGUOUS(DIFFERENT_BUILD_SAME_VERSION_CODE)`
         - `e.buildId != fixedBuildId` 且 `e.occurredAt < resolvedAt` → `OLD_BUILD`（解决前旧构建，忽略）
       - 未指定 `fixedBuildId`：
         - `e.occurredAt >= resolvedAt` → `REOCCURRED(MATCHED_FIX_VERSION_CODE)`
         - `e.occurredAt < resolvedAt` → `OLD_BUILD`（解决前同版上报，忽略）
  - 聚合优先级：存在任意 `REOCCURRED` 事件 → `REOCCURRED`（`matchedEvents/affectedDevices/sample` 取再现事件集合）；否则若 `fixedVersionCode == null` 或存在任意 `AMBIGUOUS` 事件 → `NEEDS_VERIFICATION`（`matchedEvents/affectedDevices/sample` 取待核实事件集合）；否则 → `NO_REOCCURRENCE`。
- **备选方案**：在事件写入或符号还原完成时异步回写 PG 状态。放弃原因：符号还原异步且修复锚点可随时编辑，双写会引入状态滞后与多处回调耦合；实时聚合更简单且零漂移。

### 2. 问题详情核验的事务边界与降级设计（`issuetracking`）
- **决策**：
  - 在 `issuetracking.internal.application` 中将 `IssueTrackingService.read(...)` 与 `update(...)` 的 PostgreSQL `@Transactional` 边界收口在事务辅助服务中，**事务提交后再**调用可选的 `FixVerificationEvaluator`（仅在 `apm.storage.mode=clickhouse` 装配真实 ClickHouse 实现，且仅当当前状态为 `RESOLVED` 时触发）。
  - ClickHouse 查询窗与版本对比一致：起点为当前上海自然日往前第 29 天零点（覆盖 30 天 TTL），终点为本次查询 `now`。
  - 按 `module` 单表聚合（`jvm` 查 `apm_crash_fact FINAL INNER JOIN apm_crash_state FINAL`；`anr` 查 `apm_anr_events FINAL LEFT JOIN apm_anr_symbolication FINAL`），固定按 `app_id`、正式指纹版本和 64 位指纹过滤，在 ClickHouse 侧聚合为**单行**结果，使用有界 `QueryBudget`（如 5 秒、500 万行/512 MiB 扫描、256 MiB 内存、1 MiB 响应）。
  - 若 ClickHouse 不可用、超时或未装配真实实现，`fixVerification` 降级返回 `status = UNAVAILABLE, reasons = [STORE_UNAVAILABLE]` 并记录告警日志，绝不阻塞人工状态读写，也不伪造 `NO_REOCCURRENCE`。

### 3. 版本对比目标窗口核验与外部表过滤（`health` + `issuetracking.api`）
- **决策**：
  - 在 `IssueTrackingReadPort` 新增：
    - `record ResolvedIssueAnchor(String module, String fingerprintVersion, String fingerprint, Long fixedVersionCode, String fixedBuildId, Instant resolvedAt)`
    - `List<ResolvedIssueAnchor> findResolvedAnchors(UUID appId, String module, int maxKeys)`（复用 `issue_tracking_app_status_module_idx`，超 `MAX_KEYS = 20_000` 抛 `422 QUERY_RESOURCE_LIMIT`）
  - 在 `VersionComparison` 与 `VersionIssues` 中：
    - `trackingStatus` 白名单扩展为：`all`、`unhandled`、`reoccurred`、`needs_verification`、`OPEN`、`IN_PROGRESS`、`RESOLVED`、`IGNORED`。
    - **当 `trackingStatus` 为 `reoccurred` 或 `needs_verification`**：
      - `module = native` 时直接短路返回空结果（`@trackingFilter = 0`）。
      - 从 PG 读取 `findResolvedAnchors(app, module, MAX_KEYS)`；为空直接短路返回空结果。
      - 将锚点以 TSV 外部表 `_resolved_anchors(module String, fv String, fp String, fixed_code Int64, fixed_build String, resolved_ms Int64)` 传入 ClickHouse（利用 `V25` 约束：`fixed_code = 0` 表示 `NULL`，`fixed_build = ''` 表示 `NULL`，无 TSV 特殊字符转义风险）。
      - 在 [version-issues.sql](../../../backend/src/main/resources/health/version-issues.sql) 新增可选 CTE `fix_eval`：仅扫描 `events WHERE inT AND formal` 并 `INNER JOIN _resolved_anchors USING (module, fv, fp)`，在数据库侧按上述同一判定真值表聚合出每个已解决问题的 `fixStatus`、原因集合、命中统计与代表样本；主查询 `FROM classified LEFT JOIN fix_eval USING (module, fv, fp) WHERE @trackingFilter`（位于 `classified` 之后、`countIf` 与 `row_number()` 之前），从而 100% 保持原有统计分类不漂移并精确联动分类计数与 500 页分页。
      - 在 `VersionIssues.fill` 并发漂移校验中，除检查状态仍为 `RESOLVED` 外，同时校验当前页每条记录的 `(fixedVersionCode, fixedBuildId, resolvedAt)` 与传入 `_resolved_anchors` 的快照一致；若中途变化返回可重试 `503 VERSION_COMPARISON_UNAVAILABLE`。
    - **当 `trackingStatus` 为 `all` 或 `RESOLVED`**：
      - 不向主查询传全量 `_resolved_anchors`（避免无谓开销）；在 `VersionIssues.fill` 批量取回当前页（≤ 20 条）摘要后，筛选出其中 `status == 'RESOLVED'` 的子集（≤ 20 条），调用一次轻量 ClickHouse 批量聚合查询（限定 `app_version = target`、`event_time IN [targetFrom, targetTo)` 及这 ≤ 20 个键）补齐 `tracking.fixVerification`；其余非 `RESOLVED` 正式组直接填 `NOT_APPLICABLE`。
    - `tracking` 响应对象在正式组中新增 `fixVerification` 字段（不可比组保持 `{ trackable: false }` 不变）。

### 4. 前端三态分离与手动确认重开（`frontend`）
- **问题详情面板（[IssueTrackingPanel.vue](../../../frontend/src/components/IssueTrackingPanel.vue)）**：
  - 在摘要栏与展开区将「人工状态」徽章和「修复核验」徽章分开呈现（`REOCCURRED` 警示色、`NEEDS_VERIFICATION` 提示色、`NO_REOCCURRENCE` 中性色、`UNAVAILABLE` 灰/提示色）。
  - 核验区展示：核验结论与中文原因说明、核验窗口（如近 30 天）、命中次数/影响设备数、已忽略旧构建数（若有），以及「打开命中样本」链接（跳转对应 `crash-event-detail` / `anr-event-detail`，若当前路由携带版本分析返回参数 `source=versions & v_*` 则继续透传）。
  - 当 `current.status === 'RESOLVED'` 且 `fixVerification.status` 为 `REOCCURRED` 或 `NEEDS_VERIFICATION` 且 `writable` 为真时，提供「确认重开（转为待处理）」按钮：提交 `PUT /tracking` 将 `status` 改为 `OPEN`（沿用服务端最新 `version`、原 `assigneeUserId`、原 `fixed*` 与 `note`），清空 `resolvedAt` 并追加审计；如遇 `409` 沿用现有冲突提示与重载机制。
- **版本分析页（[VersionAnalysisView.vue](../../../frontend/src/views/VersionAnalysisView.vue)）**：
  - 「处理状态」下拉框新增 `修复后再现`（`reoccurred`）与 `修复待核实`（`needs_verification`）。
  - 问题主行将统计分类、人工状态徽章与修复核验徽章三者并列区分展示；若 `fixVerification.sample` 存在，在主行提供「查看再现样本」/「查看待核实样本」链接，携带目标窗口及 F01b 白名单 `versionOrigin` 参数，确保点击返回后完整恢复版本分析页状态。

## Risks / Trade-offs

- **[Risk] SQL 内联的判定表达式与单问题核验 SQL 若分两处维护容易产生口径漂移** → Mitigation：抽取共享的 ClickHouse SQL 判定片段构造器（统一生成事件分类表达式与原因码），并在后端测试中对单问题核验与版本对比核验跑同一组真值表用例断言结果一致。
- **[Risk] `version-issues.sql` 在 `all` 模式下不查全量锚点，当前页出现 `RESOLVED` 条目时会多 1 次 ≤ 20 键的小查询** → Mitigation：该查询仅扫描目标版本时间窗与明确指纹白名单，且仅在当前页确实包含 `RESOLVED` 项时才执行（典型耗时极低）；相比每次 `all` 查询都上传全部 20,000 个锚点，整体开销更小、热路径零额外负担。
- **[Risk] 端侧时钟偏差可能导致版本 B 真实再现事件的 `occurredAt` 略早于服务端 `resolvedAt`** → Mitigation：不静默忽略此类事件，而是明确归类为 `NEEDS_VERIFICATION (OCCURRED_BEFORE_RESOLVED)` 并附样本链接，交由负责人核实判断，兼顾零漏报与零误报。

## Migration Plan

1. 无需数据库表结构迁移（PostgreSQL 与 ClickHouse 均复用现有表与索引）。
2. 接口完全向后兼容：`/tracking` 与 `/versions/compare/issues` 仅新增 `fixVerification` 字段与可选 `trackingStatus` 枚举值；回滚只需回退应用发布包。
