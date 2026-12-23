# Design

## Context

详见 [proposal.md](proposal.md) 的背景与范围。当前后端为 Java 21 / Spring Boot 模块化单体，受 [ArchitectureBaselineTests.java](../../../backend/src/test/java/com/shanshui/apmserver/ArchitectureBaselineTests.java) 模块依赖白名单约束；业务事务与权限存储在 PostgreSQL（当前最新迁移为 `V24`），遥测事件与归组查询存储在 ClickHouse（`apm_crash_fact` / `apm_crash_state` / `apm_anr_events` / `apm_anr_symbolication`）。`identity` 模块已维护 `apm_app`、`apm_user` 与 `app_member`（`OWNER / ADMIN / DEVELOPER / VIEWER`），但尚未提供应用成员列表接口。

## Goals / Non-Goals

**Goals:**
- 以独立业务模块 `issuetracking` 实现正式归组问题的持久化状态、乐观锁与只追加审计，不污染 `crash`、`anr` 或 `health` 内部实现。
- 在 PostgreSQL `V25` 一次性定型 F01a 表结构、约束和索引，预留 F01b 批量读取与状态筛选索引以及 F01c 所需的 `fixed_app_version / fixed_version_code / fixed_build_id / resolved_at` 修复锚点。
- 在 `identity` 模块补齐应用成员列表 HTTP 接口与跨模块成员查询公开端口。
- 在前端提供单一复用的 `IssueTrackingPanel.vue`，同时接入 Crash 与 ANR 问题详情页。

**Non-Goals:**
- 不在 F01a 中查询 ClickHouse 验证指纹是否存在或关联统计数据（避免跨库写耦合，同时兼容非 ClickHouse 测试模式与 30 天 TTL 后的历史跟踪记录访问）。
- 不修改 `VersionComparison`、`VersionAnalysisView.vue`、`CrashIssuesView.vue` 或 `AnrListView.vue`（版本对比集成留待 F01b）。
- 不实现修复后再现判定引擎（留待 F01c）。
- 不新增成员邀请、角色管理或用户注册能力。

## Decisions

### 1. 后端模块拆分：`issuetracking` 独立模块
- **决策**：新增 `com.shanshui.apmserver.issuetracking`（暴露 `api`，内部按 `domain / application / persistence / web` 组织），在 `ArchitectureBaselineTests` 中登记模块及白名单依赖 `Set.of("identity", "platform")`（同步允许 `bootstrap` 若需要异常/配置绑定，实际异常处理直接复用 `platform.api.QueryValidationException` 与 `identity.api.*` 即可不改 `bootstrap`）。
- **理由**：`crash` 与 `anr` 互不依赖，`health` 也仅依赖 `identity` 与 `platform`。将问题跟踪独立成模块后，后续 F01b 只需在白名单允许 `health` 依赖 `issuetracking.api`，无需把状态表塞进 `health` 或在 `crash` / `anr` 重复实现。
- **备选方案**：直接放在 `health` 模块。放弃原因：`health` 当前整体受 `apm.storage.mode=clickhouse` 条件装配，而问题跟踪纯依赖 PostgreSQL，拆开边界更清晰、单元测试也更轻量。

### 2. PostgreSQL 存储与索引设计（`V25__issue_tracking.sql`）
- **决策**：创建 `issue_tracking`（当前状态）与 `issue_tracking_audit`（只追加审计）两张表。
  - `issue_tracking` 主键：`(app_id, module, fingerprint_version, fingerprint)`。
  - 关键约束：
    - `module` 与 `fingerprint_version` 组合约束：`CHECK ((module = 'jvm' AND fingerprint_version = 'resolved-v1') OR (module = 'anr' AND fingerprint_version = 'anr-v1'))`
    - `fingerprint` 格式约束：`CHECK (fingerprint ~ '^[0-9a-f]{64}$')`
    - `status` 约束：`CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED', 'IGNORED'))`
    - `fixed_version_code` 约束：`CHECK (fixed_version_code IS NULL OR fixed_version_code > 0)`
    - `fixed_build_id` 锚点约束：`CHECK (fixed_build_id IS NULL OR fixed_version_code IS NOT NULL)`
    - `resolved_at` 一致性约束：`CHECK ((status = 'RESOLVED' AND resolved_at IS NOT NULL) OR (status <> 'RESOLVED' AND resolved_at IS NULL))`
    - 字符串卫生约束：`fixed_app_version`（≤128）与 `fixed_build_id`（≤256）使用两库均支持的 Unicode 转义范围禁止控制字符与首尾空白；`note`（≤2000）允许换行/制表符但禁止其他控制字符。
    - 乐观锁字段：`version BIGINT NOT NULL CHECK (version >= 1)`。
  - 索引：
    - `issue_tracking_app_status_module_idx ON issue_tracking (app_id, status, module)`：面向后续 F01b 按未处理/已解决状态快速扫描。
    - `issue_tracking_assignee_idx ON issue_tracking (app_id, assignee_user_id)`：使用普通联合索引支持按应用和负责人筛选。H2 不支持部分索引，代价是未指派记录也占用索引空间。
    - `issue_tracking_audit_issue_idx ON issue_tracking_audit (app_id, module, fingerprint_version, fingerprint, created_at DESC, id DESC)`：保证单问题有界倒序分页读取性能。
  - 审计快照：`issue_tracking_audit` 存储 `action`（`CREATED` / `UPDATED`）、`actor_user_id`、`before_status / after_status`、`before_assignee_user_id / after_assignee_user_id`、以及结构化变更前后的修复锚点与备注（或 JSONB `before_state` / `after_state` 列，结合显式 `before_status` / `after_status` 便于检索和 H2/PostgreSQL 兼容——为保持与仓库 JPA + H2 测试和 PostgreSQL 一致性，使用标准 `TEXT` JSON 字符串列 `before_snapshot` / `after_snapshot` 配合严格序列化 DTO，避免 H2 与 PostgreSQL 的 JSONB 方言差异）。
- **理由**：约束下推到数据库。H2 在最小外键表和 V24 基线上通过 Flyway 执行 V25，PostgreSQL Testcontainers 从空库执行完整迁移，两库复用相同的约束测试。

### 3. `identity` 成员列表与权限扩展
- **决策**：
  - 在 `AppAccessControl` 新增 `requireIssueManage(UUID appId, Authentication authentication)`（语义对齐 `OWNER / ADMIN / DEVELOPER` 可写、`VIEWER` 返回 `403 APP_ROLE_DENIED`、非成员返回 `404 APP_NOT_FOUND`）。
  - 在 `identity.api` 新增公开接口 `AppMemberLookup` 与记录 `AppMemberSummary(UUID userId, String displayName, String role, boolean active, boolean assignable)`，供 `issuetracking` 校验目标负责人是否属于该应用且处于 `ACTIVE` + 可写角色，并按 `userId` 批量解析历史审计与当前负责人的显示名称。
  - 在 `AppController` 新增 `GET /api/v1/apps/{appId}/members`（`requireView`，`Cache-Control: no-store`），返回当前应用成员列表（仅包含 `userId`、`displayName`、`role`、`assignable`，不暴露邮箱、密码哈希或跨应用用户；按角色权重和显示名称排序，结果有界）。
- **理由**：避免把 `identity.internal` 实体暴露给 `issuetracking`，完全遵守 ArchUnit `internal` 隔离规则，同时避免在详情页前端泄露不必要的用户敏感字段。

### 4. HTTP API 契约与错误语义
- **查询**：`GET /api/v1/apps/{appId}/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking`
  - 权限：`requireView`；响应 `Cache-Control: no-store`。
  - 返回结构：
    - `module`, `fingerprintVersion`, `fingerprint`
    - `tracked`: boolean（数据库中是否存在记录）
    - `version`: long（未落库时为 `0`，落库后从 `1` 递增）
    - `status`: `OPEN | IN_PROGRESS | RESOLVED | IGNORED`
    - `assignee`: `{ userId, displayName, active, member } | null`
    - `fixedAppVersion`: string | null
    - `fixedVersionCode`: number | null
    - `fixedBuildId`: string | null
    - `resolvedAt`: ISO-8601 UTC string | null
    - `note`: string | null
    - `updatedAt`: ISO-8601 UTC string | null
    - `updatedBy`: `{ userId, displayName } | null`
    - `history`: 最近最多 50 条审计项（倒序，含 `id`, `action`, `actor`, `createdAt`, `before`, `after`）
    - `historyTotal`: long（总变更次数，供前端提示是否存在更早历史）
- **写入**：`PUT /api/v1/apps/{appId}/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking`
  - 权限：`requireIssueManage`（`OWNER / ADMIN / DEVELOPER`）+ Spring Security CSRF 校验；响应 `Cache-Control: no-store`。
  - 请求体（全量提交当前表单，拒绝未知字段）：
    - `expectedVersion`: long（必填，首次创建为 `0`，更新为当前 `version`）
    - `status`: 必填枚举
    - `assigneeUserId`: UUID | null
    - `fixedAppVersion`: string | null
    - `fixedVersionCode`: number | null
    - `fixedBuildId`: string | null
    - `note`: string | null
  - 并发与幂等处理：
    - 规范化全部字段并校验合法性及负责人归属。
    - 查询当前记录：若 `expectedVersion` 与当前 `version`（不存在时为 `0`）不一致，返回 `409 ISSUE_TRACKING_CONFLICT`。
    - 若目标为已存在记录且规范化后的 6 个业务字段（`status`、`assigneeUserId`、`fixedAppVersion`、`fixedVersionCode`、`fixedBuildId`、`note`）完全未变化，组装当前状态和历史后以主键查询版本标量，若期间发生并发更新则返回 `409`，否则返回该快照，不递增 `version`、不改 `updatedAt`、不写审计行。
    - 首次创建遇到并发主键冲突（`DataIntegrityViolationException`）或更新遇到乐观锁冲突（`ObjectOptimisticLockingFailureException` / 条件更新影响 0 行），统一映射为 `409 ISSUE_TRACKING_CONFLICT`。
    - 错误码统一走 `platform.api.QueryValidationException`：`400 INVALID_ISSUE_TRACKING`、`409 ISSUE_TRACKING_CONFLICT`。

### 5. 前端组件与详情页集成设计
- **决策**：新增 `frontend/src/api/issueTrackingApi.ts`、`frontend/src/types/issueTracking.ts` 与 `frontend/src/components/IssueTrackingPanel.vue`。
- **身份判定来源**：
  - 在 [CrashEventDetailView.vue](../../../frontend/src/views/CrashEventDetailView.vue) 中，由当前加载的 `event` 计算正式组资格：`event.crashKind === 'jvm' && event.groupingKind === 'resolved' && event.symbolicationStatus === 'symbolicated' && event.fingerprintVersion === 'resolved-v1'`，并使用 `event.fingerprint`（而非可能已过期的路由指纹）。
  - 在 [AnrEventDetailView.vue](../../../frontend/src/views/AnrEventDetailView.vue) 中，由当前加载的 `event` 计算正式组资格：`event.group.status === 'formal' && event.group.fingerprintVersion === 'anr-v1'`，并使用 `event.group.fingerprint`。
  - 同组左侧切换不同上报时，`(appId, module, fingerprintVersion, fingerprint)` 保持不变，组件不重复清空已加载的跟踪状态，只更新"带入当前样本版本"按钮对应的 `sampleVersion / sampleVersionCode / sampleBuildId` 引用；当应用或问题身份变化、或认证失效时立即中止在途请求并重置草稿与状态。
- **权限呈现**：与 `CrashEventDetailView.vue` 一致，前端按当前应用 `role`（`OWNER / ADMIN / DEVELOPER`）决定显示编辑表单还是只读卡片；`AnrEventDetailView.vue` 同步从 `useAppStore()` 读取同 `appId` 角色。若后端返回 `403` 或 `409`，分别提示权限不足或状态已被他人更新并提供刷新按钮。

## Risks / Trade-offs

- **[Risk] 写入时不查 ClickHouse，可能存在为尚未出现的 64 位指纹写入跟踪记录的情况** → Mitigation：仅限已认证的 `OWNER / ADMIN / DEVELOPER` 可写，严格校验 `(module, fingerprintVersion, fingerprint)` 合法组合，保持 PG 与 ClickHouse 解耦以保障可用性与测试隔离。
- **[Risk] 成员列表随应用规模增长可能变大** → Mitigation：成员列表查询设置明确上限（如 200 条）与稳定排序，当前平台暂无开放注册与大规模成员邀请，后续多团队扩展时再引入搜索分页。
- **[Risk] 并发编辑返回 `409` 时可能丢失用户刚输入的备注** → Mitigation：前端在收到 `409` 时不自动静默覆盖草稿，明确提示"状态已被其他成员更新"并提供"重新加载最新状态"按钮。
- **[Risk] 审计历史无限增长影响单次详情加载** → Mitigation：查询通过索引 `(app_id, module, fingerprint_version, fingerprint, created_at DESC, id DESC)` 严格限制只取最近 50 条并返回 `historyTotal`，避免无界读取。

## Migration Plan

1. 部署前无需停机或数据回填；`V25__issue_tracking.sql` 仅新建两张表与索引，向后兼容现有 PostgreSQL 数据。
2. 回滚策略：如需回滚代码，新表不影响现有功能；若彻底回滚数据库迁移，仅需在确认无业务数据保留需求后删除 `issue_tracking_audit` 与 `issue_tracking` 表。
