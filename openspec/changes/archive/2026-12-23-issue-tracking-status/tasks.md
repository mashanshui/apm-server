# Tasks

## 1. 数据库迁移与模块边界

- [x] 1.1 新增 Flyway 迁移脚本 `backend/src/main/resources/db/migration/V25__issue_tracking.sql`，创建 `issue_tracking` 与 `issue_tracking_audit` 表、全部数据完整性约束（正式模块/指纹版本配对、64 位十六进制指纹、四态枚举、修复锚点一致性、`resolved_at` 与状态一致性、文本长度与控制字符约束）及 `(app_id, status, module)`、`assignee`、审计倒序索引；运行现有迁移与 schema 测试确认 H2 与 PostgreSQL（Docker 可用时）迁移通过。
- [x] 1.2 在 `ArchitectureBaselineTests` 登记 `issuetracking` 模块及其依赖白名单（仅依赖 `identity` 与 `platform`），并创建 `com.shanshui.apmserver.issuetracking` 的 `api` 与 `internal` 包结构；运行 `bash backend/gradlew -p backend test --tests '*ArchitectureBaselineTests*'` 验证架构规则通过。

## 2. 应用成员查询与问题写权限扩展（`identity`）

- [x] 2.1 在 `identity.api` 新增 `AppAccessControl.requireIssueManage(appId, authentication)` 与 `AppMemberLookup` / `AppMemberSummary` 公开端口，并在 `AppMembershipService`、`AppMemberRepository`、`AppAuthorizationService` 中实现按应用查询活跃成员、校验可写成员归属及按用户 ID 批量解析显示名称；补充单元测试验证 `OWNER/ADMIN/DEVELOPER` 允许、`VIEWER` 返回 `403`、非成员返回 `404`。
- [x] 2.2 在 `AppController` 新增 `GET /api/v1/apps/{appId}/members` 接口（`requireView`、`Cache-Control: no-store`、有界返回当前应用成员的 `userId / displayName / role / assignable` 且不暴露邮箱等敏感字段）；补充 MockMvc 测试验证成员可见性、跨应用返回 `404`、未登录返回 `401` 及无缓存响应头。

## 3. 问题跟踪核心服务与 HTTP 接口（`issuetracking`）

- [x] 3.1 实现 `issuetracking` 领域模型、输入校验与 JPA 持久化层（`IssueTracking`、`IssueTrackingAudit` 及对应 Repository），覆盖正式归组准入校验、字段规范化、`fixedBuildId` 与 `fixedVersionCode` 关联校验、乐观锁 `version` 控制、幂等无变更判断及只追加审计快照序列化；补充单元测试覆盖全部合法与非法输入分支。
- [x] 3.2 实现 `IssueTrackingService` 与 `IssueTrackingController`（`GET` 与 `PUT /api/v1/apps/{appId}/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking`），实现未落库默认 `OPEN` 返回、有界最近 50 条审计历史与总数返回、并发冲突映射 `409 ISSUE_TRACKING_CONFLICT`、负责人归属与可用性校验及关键流程成功/失败日志；补充 MockMvc 与持久化集成测试覆盖四态流转、`resolvedAt` 维护、跨应用同指纹隔离、幂等重复提交、并发 `409`、CSRF 与角色越权拦截。

## 4. 前端问题处理面板与详情页集成

- [x] 4.1 新增 `frontend/src/types/issueTracking.ts` 与 `frontend/src/api/issueTrackingApi.ts`，封装应用成员查询与问题跟踪读写接口（含 `AbortSignal` 取消支持与错误透传），并补充单元测试验证请求路径、参数编码和错误处理。
- [x] 4.2 实现共享组件 `frontend/src/components/IssueTrackingPanel.vue`，支持正式归组状态展示、状态/负责人/修复版本锚点/备注编辑、一键带入当前样本版本信息、`RESOLVED` 未填 `fixedVersionCode` 提示、变更历史列表、只读角色视图、非正式归组说明、`409` 冲突提示与重载、以及应用/问题切换和会话失效时的状态清理与迟到响应隔离；补充 Vitest 组件测试覆盖上述交互。
- [x] 4.3 将 `IssueTrackingPanel.vue` 集成到 `CrashEventDetailView.vue`（按当前事件 `crashKind=jvm`、`groupingKind=resolved`、`symbolicationStatus=symbolicated`、`fingerprintVersion=resolved-v1` 判定正式组）与 `AnrEventDetailView.vue`（按 `group.status=formal`、`group.fingerprintVersion=anr-v1` 判定正式组，并补齐当前应用角色读取），确保同组左侧切换上报共享同一跟踪记录；补充或更新 `CrashEventDetailView.test.ts` 与 `AnrEventDetailView.test.ts` 验证正式组编辑、同组切换共享、非正式组提示、只读角色及会话失效清理。

## 5. 跨端集成与基线回归检查

- [x] 5.1 运行后端相关测试与完整测试基线（`bash backend/gradlew -p backend test`），确认新增迁移、架构基线、权限与并发测试全部通过且无回归。
- [x] 5.2 运行前端类型检查、单元测试与生产构建（在 `frontend/` 下执行 `npm run type-check`、`npm test`、`npm run build`），确认零类型错误且所有测试通过。
