# Spec Delta

## ADDED Requirements

### Requirement: 登录与会话响应返回平台管理员标记

系统 MUST 在 `POST /api/v1/auth/login` 与 `GET /api/v1/session` 的成功响应中返回布尔字段 `platformAdmin`，用以标识当前已认证用户是否匹配配置项 `APM_BOOTSTRAP_ADMIN_EMAIL` 且处于 `ACTIVE` 状态。该字段 MUST 由服务端在每次认证或会话查询时依据当前配置实时判定，仅用于控制台展示入口；所有平台管理接口仍 MUST 在服务端独立校验管理员身份，不得信任客户端传参。

#### Scenario: 引导管理员登录并恢复会话

- **WHEN** 邮箱匹配 `APM_BOOTSTRAP_ADMIN_EMAIL` 的活跃用户登录或刷新页面请求 `/api/v1/session`
- **THEN** 响应中的 `platformAdmin` 为 `true`

#### Scenario: 普通用户登录并恢复会话

- **WHEN** 邮箱不匹配 `APM_BOOTSTRAP_ADMIN_EMAIL` 的普通用户登录或请求 `/api/v1/session`
- **THEN** 响应中的 `platformAdmin` 为 `false`

### Requirement: 账号停用或重置密码后立即失效全部活跃会话

当平台管理员停用某用户账号或重置该用户密码时，系统 MUST 立即销毁该用户在服务端持久化的全部活跃会话。持有旧会话 Cookie 的浏览器后续访问任一受保护接口或 `/api/v1/session` 时，系统 MUST 返回 `401 AUTH_REQUIRED`，前端 MUST 按现有会话过期流程清理本地状态并跳转登录页。

#### Scenario: 在线用户被停用后继续操作

- **WHEN** 已登录用户的账号被平台管理员停用，随后该用户浏览器发起任意受保护 API 请求
- **THEN** 服务端返回 `401 AUTH_REQUIRED`，前端清理用户与应用状态并跳转登录页提示会话过期

#### Scenario: 在线用户密码被重置后继续操作

- **WHEN** 已登录用户的密码被平台管理员重置，随后该用户浏览器发起任意受保护 API 请求
- **THEN** 服务端返回 `401 AUTH_REQUIRED`，该用户需使用新密码重新登录
