# 登录与应用管理 API

本文记录当前服务端已经实现的网页管理接口。接口默认由 Spring Security Session 保护；浏览器与后端应通过同源地址访问，状态变更请求必须携带 CSRF 请求头。

## 首次管理员、配置与数据库

正常启动需要 PostgreSQL。通过受保护的环境变量注入：

```text
APM_DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/apm
APM_DATABASE_USERNAME=apm
APM_DATABASE_PASSWORD=<数据库密码>
APM_BOOTSTRAP_ADMIN_EMAIL=admin@example.com
APM_BOOTSTRAP_ADMIN_PASSWORD=<一次性设置的管理员密码>
APM_BOOTSTRAP_ADMIN_DISPLAY_NAME=平台管理员
APM_APP_KEY_ENCRYPTION_KEY=<Base64 编码的 32 字节随机值>
```

Flyway 按顺序执行当前工作树 V1～V27。V3 在移除旧项目表并创建应用表前，会要求 `project`、`project_member`、`project_ingest_credential` 为空；非空时明确失败，不做兼容迁移或静默删除。V4 新增应用级符号表当前版本和审计，V5 新增[应用查询 Token](query-token-api.md)；V6～V14 维护[单事件本地分析](analysis-api.md)的历史结构及当前契约。V15 新增 Crash 后台任务和首次成功发布，V16 将单条发布载荷上限调整为 4 MiB；V17～V19 增加版本化 mapping、SO 元数据、版本工作及分页索引，V20 增加 Native 工作类型与发布约束，V21 固定待确认快照的失败单元计数，V22 增加 ANR 还原发布与扫描状态。升级符号处理结构前须排空未确认发布和有效租约，详见[符号表 API](symbol-api.md)和[迁移说明](../../backend/docs/knowledge-base/03-持久化与数据库迁移.md)。V23 增加[应用级 SDK 远程配置](sdk-remote-config-api.md)。V24 增加符号表版本聚合与旧无版本查询索引。V25 新增[正式归组问题跟踪与只追加审计表](issue-tracking-api.md)。V26 将 `spring_session.principal_name` 扩展至 `VARCHAR(320)`、为 `apm_user` 增加 `session_version` 列，并补充用户与成员分页索引。V27 放宽符号表上传者与审计操作者为可空，并新增 `upload_source`/`actor_source` 互斥约束以区分网页上传（`WEB`）与构建插件自动上传（`BUILD_PLUGIN`）。已发布迁移文件不改写。

`APM_BOOTSTRAP_ADMIN_EMAIL` 对应的活跃账号在运行期持续作为唯一平台管理员；引导账号初始化完成后，运行环境无需长期保留 `APM_BOOTSTRAP_ADMIN_PASSWORD`。

`APM_APP_KEY_ENCRYPTION_KEY` 没有旧变量回退，必须稳定注入并备份；丢失后已保存的 appKey 无法解密查看。生产环境不得使用仓库示例值，应通过密钥服务或受保护的环境变量注入，并将 `APM_SESSION_COOKIE_SECURE=true`。

macOS 本地全栈推荐使用 `scripts/start-dev.sh`。脚本读取仓库根目录下被 Git 忽略的 `.env.local`，通过 Docker Compose 注入配置；停止服务使用 `scripts/stop-dev.sh`。

## 会话与 CSRF

登录成功前执行会话 ID 轮换，再保存认证身份，并在成功响应刷新 `XSRF-TOKEN` Cookie；登录后的首个写请求必须读取新 Cookie。新 Cookie 搭配旧 CSRF 请求头返回 403。失败登录不保存身份，退出使当前 Session 失效。Cookie CSRF 不提供全部历史 Token 的服务端撤销注册表，不承诺撤销旧 Cookie 与旧请求头组合。

2026-10-04 已补齐 Boot 4 JDBC 会话 starter，使用既有 Flyway 表；此前单独声明 Spring Session 库并未启用 JDBC 会话。真实 PostgreSQL/HTTP 回归验证旧 Session ID 无法恢复身份、新 ID 可恢复、8 小时超时及 HttpOnly/SameSite=Lax 本地 Cookie；生产 Secure/HTTPS 仍由部署配置单独验收。

| 方法 | 路径 | 认证 | 说明 |
|---|---|---|---|
| `GET` | `/api/v1/session` | 可选 | 已登录返回当前用户（`id`、`email`、`displayName`、`platformAdmin`）；未登录或会话已失效返回 `401 AUTH_REQUIRED`，同时可下发 `XSRF-TOKEN` Cookie |
| `POST` | `/api/v1/auth/login` | CSRF | JSON `{ "email": "...", "password": "..." }`；成功建立服务端 Session 并返回当前用户（含 `platformAdmin`） |
| `POST` | `/api/v1/auth/logout` | Session + CSRF | 使当前 Session 失效，返回 `204` |

`platformAdmin` 布尔字段由服务端依据 `APM_BOOTSTRAP_ADMIN_EMAIL` 与账号 `ACTIVE` 状态实时判定，仅用于前端展示「用户管理」入口；所有平台管理接口均在服务端独立校验管理员身份。当平台管理员停用某账号或重置其密码时，服务端递增该账号的 `session_version` 并在事务提交后清理其全部 JDBC 会话，持有旧会话的后续请求立即返回 `401 AUTH_REQUIRED`。

前端应先请求 `/api/v1/session`，读取 `XSRF-TOKEN` Cookie，并在登录、退出、创建和修改请求中发送 `X-XSRF-TOKEN`。JDBC 会话 Cookie 为 HttpOnly 的 `SESSION`；补齐装配之前的 Servlet `JSESSIONID` 会话在后续部署时不迁移，用户需要重新登录。SameSite、Secure、超时可通过 `APM_SESSION_SAME_SITE`、`APM_SESSION_COOKIE_SECURE` 和 `APM_SESSION_TIMEOUT` 配置。网页请求不得把 Session、密码或 CSRF Token 写入 `localStorage`、`sessionStorage` 或 URL。

认证失败统一返回：

```json
{
  "code": "INVALID_CREDENTIALS",
  "message": "邮箱或密码错误",
  "retryable": false
}
```

不存在、停用和密码错误使用相同语义；用户无权读取应用使用 `404 APP_NOT_FOUND`，避免枚举其他应用。

## 应用接口

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/apps?query=` | 只返回当前用户有成员关系的应用；按显示名称、包名或 UUID `appId` 搜索 |
| `POST` | `/api/v1/apps` | 接收可选名称/描述和必填包名；同一事务创建应用、`OWNER` 成员和永久 appKey |
| `GET` | `/api/v1/apps/{appId}` | 查看应用基础信息、当前角色和时间元数据 |
| `PATCH` | `/api/v1/apps/{appId}` | `OWNER`/`ADMIN` 修改显示名称和描述；身份字段不可修改 |
| `GET` | `/api/v1/apps/{appId}/ingest-credential` | `OWNER`/`ADMIN` 按需查看包名和完整 appKey；禁止缓存 |
| `GET` | `/api/v1/apps/{appId}/members` | 所有应用成员查看当前应用内最多 200 名活跃成员（`userId`/`displayName`/`role`/`assignable`，不含邮箱等敏感字段）；禁止缓存，供[问题跟踪](issue-tracking-api.md)指派与历史展示 |

创建请求保留三个字段，其中只有 `packageName` 必填：

```json
{
  "name": "测试 Demo",
  "description": "用于联调的 Android 应用",
  "packageName": "com.example.app"
}
```

服务端去除包名首尾空白，但不静默改大小写；包名必须是 255 个字符以内、至少两个点分段、每段以小写字母开头，后续只允许小写字母、数字和下划线。全局重复返回 `409 PACKAGE_NAME_CONFLICT`，参数错误返回 `400`。

`name` 和 `description` 可缺失或为空；名称去除首尾空白后为空时使用 `packageName`，描述为空时保存为 `null`。服务端生成公开不可变的 UUID v4 `appId`。创建响应、列表和详情字段为 `appId`、`packageName`、`name`、`description`、`role`、`createdAt`、`updatedAt`，不包含完整 appKey、摘要、密文或 nonce：

```json
{
  "appId": "550e8400-e29b-41d4-a716-446655440000",
  "name": "com.example.app",
  "description": null,
  "packageName": "com.example.app",
  "role": "OWNER",
  "createdAt": "2026-09-01T02:00:00Z",
  "updatedAt": "2026-09-01T02:00:00Z"
}
```

凭据查询成功响应为：

```json
{
  "appId": "550e8400-e29b-41d4-a716-446655440000",
  "packageName": "com.example.app",
  "appKey": "apm_ak_<Base64URL 32 字节随机值>"
}
```

凭据响应包含 `Cache-Control: no-store, private` 与 `Pragma: no-cache`。`DEVELOPER`/`VIEWER` 查询凭据返回 `403 FORBIDDEN`，非成员返回 `404 APP_NOT_FOUND`，未登录返回 `401`。appKey 永久有效、不可轮换、不可撤销、不过期，并且只能通过删除应用后重新创建来终止；当前未提供应用删除接口。

## 应用部分更新

PATCH 仅更新出现的字段：省略 name/description 保留原值。显式 name 必须为去除首尾空白后 1～100 字符的字符串，null/空白非法；description 接受字符串或 null，null/空白表示清空，非空最长 500 字符。数字、布尔、数组、对象不强制转换为字符串，返回 INVALID_REQUEST_BODY；未知字段和身份字段也拒绝。全部字段校验后原子保存，任一非法字段不会改变其他字段或 updatedAt。

```http
PATCH /api/v1/apps/{appId}
Content-Type: application/json
X-XSRF-TOKEN: <当前 Cookie 值>

{ "name": "新名称" }
```

该请求保留原描述。只改描述可提交 `{ "description": "新描述" }`，清空可提交 `{ "description": null }`。空对象或规范化后未变化的重复请求返回当前应用且 updatedAt 不变，仍要求 OWNER/ADMIN 与 CSRF。

这是省略描述语义的不兼容调整：调用方必须显式提交 null 或空白以清空描述，不能依赖省略 description。设置页继续提交完整表单。正式回归见[后端测试](../../backend/docs/knowledge-base/06-测试与质量保障.md#按能力查证据)。

## 平台用户管理

仅配置项 `APM_BOOTSTRAP_ADMIN_EMAIL` 规范化匹配且处于 `ACTIVE` 状态的唯一平台管理员可调用以下接口；未登录返回 `401 AUTH_REQUIRED`，已登录的非平台管理员返回 `403 FORBIDDEN`。平台管理员身份不绕过应用级 `app_member` 隔离，也不能通过接口授予、移交或物理删除账号。所有响应均设置 `Cache-Control: no-store, private` 与 `Pragma: no-cache`，响应与日志均不输出明文密码或密码哈希。

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/admin/users` | 数据库侧分页查询用户；参数 `query`（最长 320 字符，按邮箱/显示名称大小写不敏感模糊匹配）、`status`（可选 `ACTIVE` / `DISABLED`）、`page`（默认 1，≥ 1）、`size`（默认 20，1～100），按 `createdAt DESC, id ASC` 排序 |
| `POST` | `/api/v1/admin/users` | 创建 `ACTIVE` 用户，请求体 `{ "email", "displayName", "password" }`，成功返回 `201` 及用户公开信息 |
| `PATCH` | `/api/v1/admin/users/{userId}` | 修改显示名称，请求体 `{ "displayName" }`，成功返回 `200` 及最新用户信息 |
| `POST` | `/api/v1/admin/users/{userId}/reset-password` | 重置密码并立即失效该用户全部活跃会话，请求体 `{ "password" }`，成功返回 `204` |
| `PATCH` | `/api/v1/admin/users/{userId}/status` | 切换账号状态（`ACTIVE` / `DISABLED`），请求体 `{ "status" }`，成功返回 `200`；停用时立即失效该用户全部活跃会话，即使目标为某应用唯一活跃 `OWNER` 仍允许停用 |

分页响应结构为 `{ "items": [...], "page": 1, "size": 20, "totalItems": 1, "totalPages": 1 }`，单条用户公开字段为 `id`、`email`、`displayName`、`status`、`platformAdmin`、`createdAt`、`updatedAt`。

输入校验与业务错误：
- 邮箱去除首尾空白并转小写且须符合完整邮箱格式（非法返回 `400 EMAIL_INVALID`，重复返回 `409 USER_EMAIL_CONFLICT`）。
- 显示名称去除首尾空白后须为 1～120 字符（`400 INVALID_DISPLAY_NAME`）；密码须为 8～128 字符且首尾不含空白（`400 INVALID_PASSWORD`）；空状态返回 `400 INVALID_STATUS`；越界分页或超长关键词分别返回 `400 INVALID_PAGE`、`400 INVALID_QUERY`。
- 目标用户不存在返回 `404 USER_NOT_FOUND`；平台管理员尝试停用自身返回 `409 SELF_DISABLE_NOT_ALLOWED`。

## 应用成员管理

原有轻量接口 `GET /api/v1/apps/{appId}/members` 保持不变，继续专供[问题跟踪](issue-tracking-api.md)返回有界（最多 200 条）活跃成员候选。应用成员管理页使用以下独立接口，全部响应设置 `Cache-Control: no-store, private` 与 `Pragma: no-cache`，对非应用成员统一返回 `404 APP_NOT_FOUND`。

| 方法 | 路径 | 权限与说明 |
|---|---|---|
| `GET` | `/api/v1/apps/{appId}/members/manage` | 所有应用成员可读；数据库侧过滤与分页，参数 `query`（最长 320，按邮箱/显示名称模糊匹配）、`role`（可选 `OWNER`/`ADMIN`/`DEVELOPER`/`VIEWER`）、`status`（可选 `ACTIVE`/`DISABLED`）、`page`（默认 1）、`size`（默认 20，1～100），按角色优先级（`OWNER` → `ADMIN` → `DEVELOPER` → `VIEWER`）、`joinedAt ASC`、`userId ASC` 排序 |
| `POST` | `/api/v1/apps/{appId}/members` | `OWNER`/`ADMIN` 按**精确邮箱**添加活跃平台用户，请求体 `{ "email", "role" }`，成功返回 `201` 及成员详情；不提供全平台用户枚举或模糊搜索接口 |
| `PATCH` | `/api/v1/apps/{appId}/members/{userId}` | `OWNER`/`ADMIN` 修改其他成员角色，请求体 `{ "role" }`，成功返回 `200` 及成员详情 |
| `DELETE` | `/api/v1/apps/{appId}/members/{userId}` | `OWNER`/`ADMIN` 移除其他成员，成功返回 `204`；被移除成员后续访问该应用任一接口立即返回 `404 APP_NOT_FOUND` |

单条成员字段为 `userId`、`email`、`displayName`、`role`、`status`、`joinedAt`；分页容器与平台用户列表一致。

角色层级与安全护栏：
- `OWNER` 可添加、修改或移除任意角色成员；`ADMIN` 仅可添加、修改和移除 `DEVELOPER`/`VIEWER` 成员，不能操作 `OWNER`/`ADMIN` 或赋予 `OWNER`/`ADMIN` 角色（否则 `403 FORBIDDEN`）；`DEVELOPER`/`VIEWER` 发起写请求返回 `403 FORBIDDEN`。
- 任何角色均不可修改自身角色或移除自身（`409 SELF_MEMBER_OPERATION_NOT_ALLOWED`）。
- 全部写操作在应用行悲观锁保护下校验业务状态：添加时目标邮箱不存在返回 `404 USER_NOT_FOUND`，账号已停用返回 `409 USER_DISABLED`，已是成员返回 `409 APP_MEMBER_CONFLICT`；修改/移除目标非成员返回 `404 APP_MEMBER_NOT_FOUND`；非提升为 `OWNER` 的修改或移除操作须确保操作后该应用仍至少保留 1 名 `ACTIVE` 状态的 `OWNER`，否则返回 `409 LAST_ACTIVE_OWNER_REQUIRED`。

## 权限与兼容边界

所有成员可读取应用、活跃成员候选、成员管理列表和查询数据，只有 `OWNER`/`ADMIN` 可修改应用名称、描述、查看 appKey 并按角色层级管理应用成员；`OWNER`/`ADMIN`/`DEVELOPER` 可维护正式归组[问题跟踪](issue-tracking-api.md)状态与创建单事件分析。平台用户管理仅限唯一引导管理员，与应用级成员权限严格分离。`/api/v1/projects/*` 不再映射到新接口；旧 `projectId`、`appPackageName`、`projectKey` 及未知字段均按请求错误处理。

Crash、卡顿和指标查询统一使用 `/api/v1/apps/{appId}/...`，网页只依赖 Session 与 `app_member` 成员关系。`X-App-Id`、`X-User-App-Ids` 等请求头不参与授权；浏览器也不会发送 Android 上报用的 `X-App-Key`。

框架正文、参数绑定、缺失项及字段校验失败以[框架请求错误](request-errors.md)为准；安全过滤链与领域专项错误保留原语义。
