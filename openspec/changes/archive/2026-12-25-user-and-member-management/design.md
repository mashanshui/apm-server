# Design

## Context

当前 `identity` 模块基于 PostgreSQL、Spring Security 与 Spring Session JDBC 管理平台账号（`apm_user`）、应用成员关系（`app_member`）与网页会话（`spring_session`）。现有系统仅通过启动期环境变量 `APM_BOOTSTRAP_ADMIN_EMAIL` / `APM_BOOTSTRAP_ADMIN_PASSWORD` 创建引导管理员，应用成员仅在创建应用时自动写入 `OWNER`，且已有一个面向问题跟踪指派下拉的轻量接口 `GET /api/v1/apps/{appId}/members`（仅返回最多 200 名 `ACTIVE` 成员的非邮箱字段）。动因与范围见 [proposal.md](proposal.md)，行为契约见各 `specs/` 文件。

另外核对代码后发现两处底层约束需在设计中解决：
1. `V1__management_schema.sql` 中 `spring_session.principal_name` 为 `VARCHAR(100)`，而 `apm_user.email_normalized` 允许最长 `VARCHAR(320)`。
2. 测试配置 `backend/src/test/resources/application.properties` 排除了 `JdbcSessionAutoConfiguration`，仅 PostgreSQL 集成环境装配 `JdbcIndexedSessionRepository`。

## Goals / Non-Goals

**Goals:**
- 在 `identity` 模块内部完成唯一平台管理员判定、平台用户生命周期管理、应用成员分级管理及即时会话失效，保持现有模块边界（遵守 ArchUnit 约束）。
- 在数据库侧完成全部列表过滤、排序与分页，并通过应用行悲观锁保证“至少保留一名活跃 `OWNER`”在并发下的强一致性。
- 复用现有浅色 PC 控制台布局（`AppLayout.vue`）、`src/api/http.ts`（Cookie + CSRF + 401 处理）与会话 Store，新增 `/users` 与 `/apps/:appId/members` 独立页面。

**Non-Goals:**
- 不引入平台级多管理员角色分配、开放注册、找回密码、OIDC/SSO 或个人自助改密。
- 不改变 Android 上报端（`X-App-Key`）、Agent 只读查询（Bearer 查询 Token）与分析 Worker（Bearer Worker 凭据）三条独立安全链。
- 不修改既有 `GET /api/v1/apps/{appId}/members` 问题跟踪活跃成员列表的返回结构。

## Decisions

### 1. 唯一平台管理员判定机制

- **决定**：新增 `PlatformAdminAccess`（`identity.internal.application`），在每次认证、会话查询与管理请求时，通过比对当前已认证用户的规范化邮箱与 `AuthProperties.bootstrapAdminEmail`（去除首尾空白并转小写）且确认数据库中该账号为 `ACTIVE` 来判定平台管理员身份。`CurrentUserResponse` 新增 `boolean platformAdmin` 字段；平台管理接口统一校验 `requirePlatformAdmin(authentication)`，未登录返回 `401 AUTH_REQUIRED`，非平台管理员返回 `403 FORBIDDEN`。
- **理由**：用户明确要求平台管理员唯一且固定为环境变量指定的引导管理员；按配置实时判定无需维护多管理员数据状态或移交逻辑，也不会在数据库留下可被意外篡改的提权字段。引导账号初始化完成后，运行环境只需保留 `APM_BOOTSTRAP_ADMIN_EMAIL`，不必长期保留 `APM_BOOTSTRAP_ADMIN_PASSWORD`。
- **替代方案**：在 `apm_user` 增加 `platform_role` 列。因不需要页面内授予/撤销平台管理员，增加持久列反而会造成“环境变量与数据库字段不一致”的双重事实源，故不采用。

### 2. 停用账号与重置密码的即时会话失效（双保险）

- **决定**：采用**数据库会话版本校验 + 主动清理 `spring_session`** 的双重保障：
  1. 新增 Flyway 迁移 `V26__user_management_session_guard.sql`：
     - 将 `spring_session.principal_name` 从 `VARCHAR(100)` 扩展为 `VARCHAR(320)`，与 `apm_user.email_normalized` 对齐；
     - 在 `apm_user` 增加 `session_version BIGINT NOT NULL DEFAULT 0`；
     - 增加数据库分页查询所需复合索引：`apm_user(status, created_at DESC, id)` 与 `app_member(app_id, role, created_at ASC, user_id)`。
  2. `AppUserPrincipal` 在登录构造时携带 `sessionVersion`（实现 `Serializable` 兼容现有会话序列化）；每当停用账号或重置密码时，在同一事务内更新字段并递增 `session_version`。
  3. 事务提交后，通过可选注入 `ObjectProvider<FindByIndexNameSessionRepository<? extends Session>>` 按 `emailNormalized` 查找并删除目标用户的全部 JDBC 会话记录（物理清理 `spring_session` 行）。
  4. 在网页安全链（`@Order(2)`）中注册轻量级校验过滤器（`ActiveUserSessionFilter`，置于认证恢复之后、业务控制之前）：当请求携带已认证的 `AppUserPrincipal` 时，按主键单行查询 `apm_user` 的 `(status, session_version)`；若用户不存在、非 `ACTIVE` 或 `session_version` 不一致，立即调用 `session.invalidate()`、清空 `SecurityContextHolder` 并返回 `401 AUTH_REQUIRED`（对 `/api/v1/session` 同样触发清理并返回 `401 AUTH_REQUIRED`）。
- **理由**：仅依赖 `FindByIndexNameSessionRepository` 在排除 `JdbcSessionAutoConfiguration` 的 H2/MockMvc 测试下无效，且在并发请求期间存在短暂窗口；加上 `session_version` 单行主键校验后，无论是真实 PostgreSQL 部署还是无 JDBC Session 的容器测试，都能保证零窗口即时失效，且每次查询为单主键索引点查，开销极低。
- **替代方案**：仅在 `spring_session` 表按 `principal_name` 执行原生 SQL 删除。无法覆盖并发在途会话在响应写回时的竞争，也不兼容 H2/MockMvc 测试环境。

### 3. 后端 REST API 契约与错误语义

所有管理接口均挂载在网页默认安全链（`@Order(2)`），自动受 JDBC Session 与 SPA CSRF（`XSRF-TOKEN` + `X-XSRF-TOKEN`）保护；所有返回列表或敏感状态的响应均携带 `Cache-Control: no-store, private` 与 `Pragma: no-cache`。

**平台用户管理（`PlatformUserController`，路径 `/api/v1/admin/users`）：**
- `GET /api/v1/admin/users?query=&status=&page=1&size=20`：数据库侧过滤与分页，`page >= 1`，`1 <= size <= 100`（越界返回 `400`）；按 `createdAt DESC, id ASC` 排序，返回 `{ items, page, size, totalItems, totalPages }`。每项包含 `id`、`email`、`displayName`、`status`、`platformAdmin`、`createdAt`、`updatedAt`。
- `POST /api/v1/admin/users`：请求体 `{ email, displayName, password }`，校验邮箱、显示名称（1～120）、密码（8～128，无首尾/全空白），BCrypt 加密落库，返回 `201` 及用户公开信息；邮箱重复返回 `409 USER_EMAIL_CONFLICT`。
- `PATCH /api/v1/admin/users/{userId}`：请求体 `{ displayName }`，仅更新显示名称；用户不存在返回 `404 USER_NOT_FOUND`。
- `POST /api/v1/admin/users/{userId}/reset-password`：请求体 `{ password }`，校验后更新哈希、递增 `session_version` 并清理会话，返回 `204`。
- `PATCH /api/v1/admin/users/{userId}/status`：请求体 `{ status }`（`ACTIVE` / `DISABLED`）；禁止停用平台管理员自身（返回 `409 SELF_DISABLE_NOT_ALLOWED`）；切换为 `DISABLED` 时递增 `session_version` 并清理会话，返回 `200` 及最新用户信息。

**应用成员管理（`AppMemberManagementController`，路径 `/api/v1/apps/{appId}/members`）：**
- 保留现有 `AppController.members`（`GET /api/v1/apps/{appId}/members`）专供问题跟踪活跃可指派下拉，避免影响已有契约和测试。
- `GET /api/v1/apps/{appId}/members/manage?query=&role=&status=&page=1&size=20`：任意应用成员可调用（`requireView`，非成员 `404 APP_NOT_FOUND`）；数据库侧按邮箱/显示名称模糊过滤、按 `role` / `status` 精确筛选并分页（`page >= 1`，`1 <= size <= 100`），按角色优先级（`OWNER` -> `ADMIN` -> `DEVELOPER` -> `VIEWER`）、加入时间升序、`userId` 升序排序。每项包含 `userId`、`email`、`displayName`、`role`、`status`、`joinedAt`。
- `POST /api/v1/apps/{appId}/members`：请求体 `{ email, role }`；仅 `OWNER` / `ADMIN` 可写；目标邮箱按精确规范化匹配，不存在返回 `404 USER_NOT_FOUND`，状态为 `DISABLED` 返回 `409 USER_DISABLED`，已是成员返回 `409 APP_MEMBER_CONFLICT`；`ADMIN` 仅允许分配 `DEVELOPER`/`VIEWER`（否则 `403 FORBIDDEN`），成功返回 `201` 及成员详情。
- `PATCH /api/v1/apps/{appId}/members/{userId}`：请求体 `{ role }`；禁止操作自身（`409 SELF_MEMBER_OPERATION_NOT_ALLOWED`）；`ADMIN` 仅可操作目标当前角色为 `DEVELOPER`/`VIEWER` 且新角色为 `DEVELOPER`/`VIEWER` 的成员（否则 `403 FORBIDDEN`）；目标非成员返回 `404 APP_MEMBER_NOT_FOUND`；若操作涉及将 `OWNER` 降级，必须在应用行锁下校验剩余 `ACTIVE` `OWNER` 数量 ≥ 1（否则 `409 LAST_ACTIVE_OWNER_REQUIRED`）。
- `DELETE /api/v1/apps/{appId}/members/{userId}`：禁止移除自身（`409 SELF_MEMBER_OPERATION_NOT_ALLOWED`）；`ADMIN` 仅可移除 `DEVELOPER`/`VIEWER`（否则 `403 FORBIDDEN`）；目标非成员返回 `404 APP_MEMBER_NOT_FOUND`；若移除 `OWNER`，在应用行锁下校验剩余 `ACTIVE` `OWNER` 数量 ≥ 1（否则 `409 LAST_ACTIVE_OWNER_REQUIRED`）；成功返回 `204`。

### 4. 应用成员并发写保护

- **决定**：复用 `ApmAppRepository` 现有的悲观写锁模式（新增或复用 `lockApp(appId)` 执行 `SELECT ... FOR UPDATE` 锁定 `apm_app` 行），在 `POST`、`PATCH`、`DELETE` 成员写事务开始时先校验权限再锁定目标应用行，随后统计当前应用活跃 `OWNER` 数并执行写操作。
- **理由**：与 `AppQueryTokenService` 限制 Token 上限的既有模式完全一致，无需额外分布式锁，即可在多并发请求同时降级或移除不同 `OWNER` 时保证严格串行化，杜绝应用变为无活跃 `OWNER`。

### 5. 前端信息架构与密码/状态安全边界

- **路由与导航**：
  - `CurrentUser`（[auth.ts](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/types/auth.ts)）新增 `platformAdmin: boolean`。
  - 路由表新增 `/users`（`name: 'platform-users'`，`meta: { requiresAuth: true }`）与 `/apps/:appId/members`（`name: 'app-members'`，`meta: { requiresAuth: true, appContext: true }`）。
  - `AppLayout.vue`：工作区分组在 `session.user?.platformAdmin` 为 `true` 时渲染「用户管理」链接；应用分组在「应用设置」旁渲染「成员管理」链接；`switchApp` 增加 `route.name === 'app-members'` 分支，切换应用时跳转到目标应用的 `app-members`。
- **密码安全边界**：
  - 随机密码在前端使用 `window.crypto.getRandomValues` 生成 16 位不含易混淆空白字符的大小写字母+数字密码，仅保存在弹窗组件局部 `ref` 中；创建/重置成功后在结果条中提供一次性复制按钮，关闭弹窗、切换路由或会话失效时立即清空，严禁写入 Pinia Store、Web Storage、URL 或 `console`。
- **迟到响应与失权保护**：
  - `UsersView.vue` 与 `AppMembersView.vue` 均使用 `AbortController` + 请求序号拦截切换页码/筛选/应用后的迟到响应；`AppMembersView.vue` 在切换 `appId` 时立即重置筛选、页码、列表与添加表单，并随 `apps.loadOne(appId)` 重新获取当前用户角色。
  - `App.vue` 失权监听器可按需扩展覆盖 `app-members`，或由页面对 `404`/`403` 给出明确状态提示并返回应用列表。

## Risks / Trade-offs

- **[唯一活跃 Owner 被平台管理员停用后产生无主应用]** → 遵循“安全优先”原则允许平台管理员立刻停用风险/离职账号，不阻塞封禁；停用二次确认弹窗明确提示影响；若事后确需恢复无主应用，平台管理员可重新启用该账号完成交接，或在后续演进中单独设计管理员应急接管流程。
- **[网页安全链每次已认证请求新增 1 次 `apm_user` 主键查询]** → 仅查询 `(status, session_version)` 轻量投影且走主键索引，单次开销微秒级，换取停用与重置密码的零窗口即时生效，且不依赖 JDBC Session 装配。
- **[已有在线会话反序列化兼容]** → `AppUserPrincipal` 新增 `sessionVersion` 字段时，需明确指定稳定 `serialVersionUID`（或升级发布后旧会话因 `sessionVersion` 缺失触发重新登录，引导用户重新登录一次即可，符合当前初次开发阶段不背历史兼容包袱的原则）。

## Migration Plan

1. 执行后端 Flyway 迁移 `V26__user_management_session_guard.sql`（向后兼容增量迁移：扩展 `spring_session.principal_name` 长度、为 `apm_user` 添加带默认值 `0` 的 `session_version` 列、补充两个查询索引）。
2. 确认运行环境中 `APM_BOOTSTRAP_ADMIN_EMAIL` 配置为平台管理员邮箱（已有引导管理员账号无需重新配置密码）。
3. 部署后端与前端新版本；若旧会话反序列化出现版本变化，用户刷新后按标准 `401` 流程重新登录即可。
4. 回滚策略：如需回滚代码，新增索引与 `session_version` 默认列不影响旧版查询；只需停用新前端入口并回退后端版本。
