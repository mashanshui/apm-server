# 问题跟踪 API

[API 目录](README.md) · [登录与应用管理 API](app-api.md) · [Crash API](crash-api.md) · [ANR API](anr-api.md)

本文记录正式归组问题的处理状态跟踪与变更历史接口。全部接口均依赖服务端登录会话（Session）与 PostgreSQL `app_member` 应用成员关系校验，响应统一携带 `Cache-Control: no-store`；写入接口另需携带 SPA CSRF 请求头（`X-XSRF-TOKEN`）。

## 适用范围与归组准入

问题跟踪按 `(appId, module, fingerprintVersion, fingerprint)` 唯一隔离存储，同一应用同一正式问题下的多次上报共享同一条处理记录；不同应用或不同模块的相同指纹完全隔离。

首版仅允许以下正式归组读写，临时归组、Native 归组、单事件组或非法指纹均返回 `400 INVALID_ISSUE_TRACKING`：

| `module` | 允许的 `fingerprintVersion` | `fingerprint` 格式 |
|---|---|---|
| `jvm` | `resolved-v1` | 64 位小写十六进制字符串（`^[0-9a-f]{64}$`） |
| `anr` | `anr-v1` | 64 位小写十六进制字符串（`^[0-9a-f]{64}$`） |

服务端不查询 ClickHouse 校验指纹当前是否仍在遥测保留期内，便于保留跨保留期的历史处理记录。

## 接口清单

以下路径均相对 `/api/v1/apps/{appId}`：

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| `GET` | `/members` | 任意应用成员 | 返回当前应用内最多 200 名活跃成员（仅 `userId`、`displayName`、`role`、`assignable`），按角色权重（`OWNER`→`ADMIN`→`DEVELOPER`→`VIEWER`）、显示名称与 `userId` 排序，禁止缓存 |
| `GET` | `/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking` | 任意应用成员 | 读取当前处理状态与最近最多 50 条变更历史；未落库时返回默认 `OPEN` 状态（`tracked=false`、`version=0`） |
| `PUT` | `/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking` | `OWNER` / `ADMIN` / `DEVELOPER` + CSRF | 全量保存处理状态、负责人、修复版本锚点与备注，使用 `expectedVersion` 执行乐观锁并发保护并追加只读审计记录 |

非应用成员访问上述任一接口均返回 `404 APP_NOT_FOUND`；`VIEWER` 调用 `PUT` 返回 `403 FORBIDDEN`；未登录返回 `401 AUTH_REQUIRED`。

## 查询当前状态与历史

```http
GET /api/v1/apps/{appId}/issues/jvm/resolved-v1/{fingerprint}/tracking
```

### 响应示例（已落库）

```json
{
  "module": "jvm",
  "fingerprintVersion": "resolved-v1",
  "fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "tracked": true,
  "version": 2,
  "status": "RESOLVED",
  "assignee": {
    "userId": "550e8400-e29b-41d4-a716-446655440001",
    "displayName": "开发者",
    "active": true,
    "member": true
  },
  "fixedAppVersion": "2.1.0",
  "fixedVersionCode": 210,
  "fixedBuildId": "build-210",
  "resolvedAt": "2026-12-23T08:00:00Z",
  "note": "已在主流程判空修复",
  "updatedAt": "2026-12-23T08:00:00Z",
  "updatedBy": {
    "userId": "550e8400-e29b-41d4-a716-446655440001",
    "displayName": "开发者"
  },
  "history": [
    {
      "id": 12,
      "action": "UPDATED",
      "actor": {
        "userId": "550e8400-e29b-41d4-a716-446655440001",
        "displayName": "开发者"
      },
      "createdAt": "2026-12-23T08:00:00Z",
      "before": {
        "status": "IN_PROGRESS",
        "assigneeUserId": "550e8400-e29b-41d4-a716-446655440001",
        "fixedAppVersion": "2.1.0",
        "fixedVersionCode": 210,
        "fixedBuildId": null,
        "note": "排查中",
        "resolvedAt": null
      },
      "after": {
        "status": "RESOLVED",
        "assigneeUserId": "550e8400-e29b-41d4-a716-446655440001",
        "fixedAppVersion": "2.1.0",
        "fixedVersionCode": 210,
        "fixedBuildId": "build-210",
        "note": "已在主流程判空修复",
        "resolvedAt": "2026-12-23T08:00:00Z"
      }
    }
  ],
  "historyTotal": 2
}
```

### 字段语义

- `tracked`：数据库中是否已有跟踪记录；为 `false` 时 `version=0`、`status="OPEN"`、`assignee/fixed*/resolvedAt/note/updatedAt/updatedBy` 均为 `null`、`history=[]`、`historyTotal=0`。
- `assignee`：返回 `{ userId, displayName, active, member }`；若原负责人已被禁用或退出应用，`userId` 仍保留，`active`/`member` 如实标注，已退出应用时 `displayName` 为 `null`（不跨应用查全局用户表）。
- `resolvedAt`：由服务端自动维护。首次进入 `RESOLVED` 时写入当前 UTC 时间（微秒精度）；维持 `RESOLVED` 再次编辑其他字段时保留原 `resolvedAt`；切出 `RESOLVED` 时清空为 `null`。
- `history` / `historyTotal`：`history` 按 `(createdAt DESC, id DESC)` 返回最近最多 50 条审计项；`historyTotal` 等于当前 `version`（总有效变更次数）。`action` 为 `CREATED` 时 `before` 为 `null`，为 `UPDATED` 时包含完整变更前后快照。

## 更新处理状态

```http
PUT /api/v1/apps/{appId}/issues/jvm/resolved-v1/{fingerprint}/tracking
Content-Type: application/json
X-XSRF-TOKEN: <当前 Cookie 值>

{
  "expectedVersion": 1,
  "status": "RESOLVED",
  "assigneeUserId": "550e8400-e29b-41d4-a716-446655440001",
  "fixedAppVersion": "2.1.0",
  "fixedVersionCode": 210,
  "fixedBuildId": "build-210",
  "note": "已在主流程判空修复"
}
```

### 字段校验与规范化

请求体仅接受以下 7 个字段，拒绝任何未知字段（含 `resolvedAt`）或非声明类型的宽松 JSON 转换：

| 字段 | 类型 | 校验规则 |
|---|---|---|
| `expectedVersion` | 非负整数 | 必填；首次创建须为 `0`，更新须等于当前 `version` |
| `status` | 字符串枚举 | 必填，严格区分大小写：`OPEN`、`IN_PROGRESS`、`RESOLVED`、`IGNORED`，支持四态任意流转 |
| `assigneeUserId` | UUID 字符串或 `null` | 可选；标准 36 位连字符 UUID，非空时必须是当前应用内 `ACTIVE` 且角色为 `OWNER`/`ADMIN`/`DEVELOPER` 的成员 |
| `fixedAppVersion` | 字符串或 `null` | 可选；空串按 `null` 清空，非空须 ≤ 128 Unicode 码点，不得包含控制字符或首尾空白 |
| `fixedVersionCode` | 正整数或 `null` | 可选；必须 `> 0`；在 `RESOLVED` 状态下允许留空 |
| `fixedBuildId` | 字符串或 `null` | 可选；空串按 `null` 清空，非空须 ≤ 256 Unicode 码点、不得包含控制字符或首尾空白，且填写时必须同时提供正整数 `fixedVersionCode` |
| `note` | 字符串或 `null` | 可选；允许换行、回车与制表符，禁止其他控制字符；去除首尾空白后为空按 `null` 清空，非空须 ≤ 2000 Unicode 码点 |

### 并发保护与幂等

- **乐观锁冲突**：`expectedVersion` 与数据库当前版本不一致、首次创建发生主键并发冲突或更新时条件版本不匹配，均返回 `409 ISSUE_TRACKING_CONFLICT`。
- **幂等重复提交**：对已存在记录提交规范化后与当前状态完全一致的 6 个业务字段，服务端不递增 `version`、不修改 `updatedAt`、不追加审计记录，并在返回前再次核对当前版本号，若期间发生并发写入仍返回 `409 ISSUE_TRACKING_CONFLICT`。

## 错误语义

| HTTP 状态码 | 错误码 | 场景 |
|---|---|---|
| `400` | `INVALID_ISSUE_TRACKING` | 非正式归组、非法指纹、未知字段、类型错误、字段超长/含非法字符、填 `fixedBuildId` 缺 `fixedVersionCode`，或目标负责人不属于本应用/被禁用/为 `VIEWER` |
| `401` | `AUTH_REQUIRED` | 未登录或会话已失效 |
| `403` | `FORBIDDEN` | `VIEWER` 尝试写入，或缺少/不匹配 CSRF Token |
| `404` | `APP_NOT_FOUND` | 目标应用不存在或当前用户不是该应用成员 |
| `409` | `ISSUE_TRACKING_CONFLICT` | `expectedVersion` 过期或发生并发写入冲突 |

通用正文解析与路径参数类型错误见[框架请求错误](request-errors.md)。
