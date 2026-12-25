# Tasks

## 1. 数据库迁移与会话即时失效基础

- [x] 1.1 新增 Flyway 迁移 `backend/src/main/resources/db/migration/V26__user_management_session_guard.sql`，将 `spring_session.principal_name` 扩展为 `VARCHAR(320)`、为 `apm_user` 增加 `session_version BIGINT NOT NULL DEFAULT 0` 并补充 `apm_user(status, created_at DESC, id)` 与 `app_member(app_id, role, created_at ASC, user_id)` 索引；更新 `AppUser` 实体与领域方法（修改显示名、重置密码并递增 `session_version`、启停状态并在停用时递增 `session_version`），通过后端单元测试与迁移校验测试验证实体映射和字段约束。
- [x] 1.2 实现 `PlatformAdminAccess`（依据 `APM_BOOTSTRAP_ADMIN_EMAIL` 与 `ACTIVE` 状态实时判定唯一平台管理员）、扩展 `CurrentUserResponse` 返回 `platformAdmin` 字段，并在 `AppUserPrincipal` 中携带 `sessionVersion`；编写认证控制器与 `PlatformAdminAccess` 测试，验证引导管理员与普通用户登录及 `/api/v1/session` 响应中的 `platformAdmin` 值正确。
- [x] 1.3 实现 `UserSessionInvalidator`（可选调用 `FindByIndexNameSessionRepository` 清理指定邮箱的全部 JDBC 会话）与网页安全链内的 `ActiveUserSessionFilter`（校验当前认证用户的 `status == ACTIVE` 及 `session_version` 一致，否则销毁会话并返回 `401 AUTH_REQUIRED`）；补充 MockMvc 与会话校验测试，验证停用账号或重置密码后旧会话立即被拒绝。

## 2. 后端平台用户管理接口（`/api/v1/admin/users`）

- [x] 2.1 在 `identity` 模块实现 `PlatformUserManagementService` 与 `AppUserRepository` 数据库侧分页/筛选查询（关键词模糊匹配邮箱与显示名称、状态筛选、默认 20 最大 100 条、`createdAt DESC, id ASC` 排序），并补充输入校验（邮箱规范化、显示名称 1～120、密码 8～128 且无首尾/全空白）与异常定义（`USER_EMAIL_CONFLICT`、`USER_NOT_FOUND`、`SELF_DISABLE_NOT_ALLOWED`）及 `ApiExceptionHandler` 映射；编写服务层单测覆盖创建、改名、重置密码、启停、重复邮箱、非法密码和禁止自停用。
- [x] 2.2 实现 `PlatformUserController`（`GET /api/v1/admin/users`、`POST /api/v1/admin/users`、`PATCH /api/v1/admin/users/{userId}`、`POST /api/v1/admin/users/{userId}/reset-password`、`PATCH /api/v1/admin/users/{userId}/status`），所有接口强制平台管理员鉴权与 `Cache-Control: no-store, private` 且日志不记录明文密码；编写 MockMvc 集成测试验证未登录 401、普通用户 403、CSRF 校验、分页越界 400、停用/重置后旧会话立刻 401 及引导管理员仍无法访问非成员应用（404）。

## 3. 后端应用成员管理接口（`/api/v1/apps/{appId}/members`）

- [x] 3.1 在 `AppMemberRepository` 与 `ApmAppRepository` 补充数据库侧成员管理分页查询（按邮箱/显示名、角色、状态过滤，按角色优先级和加入时间排序，返回含 `email`/`status`/`joinedAt` 投影）及应用行悲观锁查询；在 `identity` 模块实现 `AppMemberManagementService` 及异常映射（`USER_NOT_FOUND`、`USER_DISABLED`、`APP_MEMBER_CONFLICT`、`APP_MEMBER_NOT_FOUND`、`SELF_MEMBER_OPERATION_NOT_ALLOWED`、`LAST_ACTIVE_OWNER_REQUIRED`），实现精确邮箱添加、角色层级校验（`ADMIN` 仅管理 `DEVELOPER`/`VIEWER`）、禁止自改/自删及行锁下保留至少 1 名活跃 `OWNER` 的护栏，并通过服务层单测验证所有权限矩阵与边界条件。
- [x] 3.2 实现 `AppMemberManagementController`（`GET /api/v1/apps/{appId}/members/manage`、`POST /api/v1/apps/{appId}/members`、`PATCH /api/v1/apps/{appId}/members/{userId}`、`DELETE /api/v1/apps/{appId}/members/{userId}`），响应设置 `Cache-Control: no-store, private` 并保持原有 `GET /api/v1/apps/{appId}/members` 问题跟踪活跃成员列表接口不变；编写 MockMvc 集成测试覆盖四类角色读写权限、非成员 404、已停用用户不可添加、移除后目标用户立即 404 及问题跟踪成员接口回归。

## 4. 前端会话、导航与路由集成

- [x] 4.1 更新前端 `CurrentUser` 类型（增加 `platformAdmin: boolean`）、`router/index.ts`（新增 `/users` 与 `/apps/:appId/members` 路由）及 `AppLayout.vue`（侧栏工作区按 `platformAdmin` 条件展示「用户管理」、应用侧栏在「应用设置」附近展示「成员管理」、应用切换器支持在 `app-members` 间切换并清理旧应用上下文）；更新并补充 `AppLayout.test.ts` 与会话/路由测试，验证导航可见性、高亮状态与切换行为。

## 5. 前端平台用户管理页面（`/users`）

- [x] 5.1 新增 `frontend/src/types/platformUser.ts` 与 `frontend/src/api/platformUserApi.ts`（封装平台用户分页查询、创建、改名、重置密码、切换状态接口，复用 `requestJson` 的 Cookie/CSRF 与 `AbortSignal`），以及安全随机密码生成工具（基于 `crypto.getRandomValues` 生成 16 位强随机密码）；编写 `platformUserApi.test.ts` 验证请求路径、参数编码与错误处理。
- [x] 5.2 实现 `frontend/src/views/UsersView.vue`（支持搜索、状态筛选、分页、创建用户弹窗、编辑显示名弹窗、重置密码弹窗、停用二次确认与启用操作；创建/重置支持手填与一键随机生成及单次结果复制，关闭/离页清空明文密码；非平台管理员访问展示无权提示不发管理请求，迟到响应自动丢弃）；编写 `UsersView.test.ts` 覆盖正常流程、随机密码生成/复制与清理、表单校验、非管理员拦截、失败重试与空态。

## 6. 前端应用成员管理页面（`/apps/:appId/members`）

- [x] 6.1 新增 `frontend/src/types/appMember.ts` 与 `frontend/src/api/appMemberApi.ts`（封装 `/members/manage` 分页查询、精确邮箱添加、修改角色、移除成员接口并支持 `AbortSignal`）；编写 `appMemberApi.test.ts` 验证编码、方法与错误传播。
- [x] 6.2 实现 `frontend/src/views/AppMembersView.vue`（面向全部成员展示含邮箱、角色、账号状态与加入时间的分页列表及搜索/筛选；对 `OWNER`/`ADMIN` 提供精确邮箱添加表单与按角色层级受控的行内角色切换、移除二次确认，对自身行禁用自操作，对 `DEVELOPER`/`VIEWER` 显示只读状态；切换 `appId` 时清空筛选、表单与旧数据并丢弃迟到响应）；编写 `AppMembersView.test.ts` 覆盖四类角色 UI 差异、精确邮箱添加错误提示、角色修改与移除确认、应用切换防串数据。

## 7. 全链路整合验证

- [x] 7.1 在仓库根目录执行后端全量测试 `bash backend/gradlew -p backend test`（含 ArchUnit 架构检查与新增单测/MockMvc 测试），确认全部通过且无跨模块 `internal` 违规。
- [x] 7.2 在 `frontend/` 目录执行 `npm test`、`npm run typecheck` 与 `npm run build`，确认全部测试通过且无类型或构建错误。
- [x] 7.3 在真实或容器化 PostgreSQL 环境下验证 `V26` Flyway 迁移、`JdbcIndexedSessionRepository` 停用/重置密码立即清会话以及 1280/1440/1920 桌面视口下 `/users` 与 `/apps/:appId/members` 的界面交互和无横向滚动表现。

## Workflow follow-up

- 实现并完成验证后，通过 OpenSpec 归档流程归档 `user-and-member-management` 变更，并由归档生命周期动作自动调用 `$knowledge-sync` 同步平台/后端/前端知识库与 API 文档。
