# 用户分析查询 API

应用成员在 ClickHouse 模式下通过 `POST /api/v1/apps/{appId}/user-analysis/query` 只读查询。使用[网页会话和 CSRF](app-api.md#会话与-csrf)，响应禁止缓存。身份条件只放在 JSON 请求体中。沿用[客户端身份约定](../client-integration/README.md)，不接受业务账号作为查询条件。

## 请求

以下示例使用合成摘要，实际查询请替换为详情返回的设备 ID 和目标时间窗口。

```json
{
  "view": "timeline",
  "timeField": "occurredAt",
  "from": 1797120000000,
  "to": 1797206400000,
  "types": ["app_start", "java_crash", "native_crash", "anr", "jank", "memory_leak"],
  "deviceId": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "limit": 50
}
```

| 字段 | 规则 |
|---|---|
| `view` | `list` 可省略全部身份，`timeline` 至少提供一项非空身份 |
| `timeField` | `receivedAt` 按服务端接收时间，`occurredAt` 按客户端发生时间 |
| `from`、`to` | UTC 毫秒，起点非负，左闭右开，跨度大于零且不超过 31 天 |
| `types` | 1～9 项，示例为页面默认六类，另可选 `fps`、`suspension`、`memory_peak`，重复类型去重 |
| `deviceId` | 64 位十六进制部署级加盐 SHA-256 摘要，大小写均可，禁止传原始安装 ID |
| `sessionId`、`processId` | 启动和进程实例，输入长度上限分别为 16384 和 36。三项身份去除首尾空白后取精确交集，空白视作省略 |
| `limit`、`cursor` | 每页 1～100 条，默认 50。首请求省略游标，续页原样带回并保持应用、视图、筛选和页大小不变 |

## 响应与分页

成功返回 `items` 和可空 `nextCursor`，末页游标为空。每项包含 `type`、`eventId`、毫秒时间 `occurredAt` 和 `receivedAt`、`deviceId`、`sessionId`、`processId`、`appVersion`、`deviceModel` 与最多 160 字符的 `summary`。空身份不推断。内存泄漏按报告计，摘要只展示已知 KOOM 原因，其他值显示“内存泄漏报告”。性能汇总按源记录计，不再展开峰值或计入日聚合。

memory_peak 摘要按同一运行展示 PSS、VSS 和 Java 堆的 MiB 值，缺项显示“—”，三项峰值可能不同时。memory_leak 的 reanalysis 标为历史堆重分析，进程身份只代表接收进程，原转储进程未知。

列表按所选时间、类型和事件 ID 降序，时间线始终按发生时间、类型和事件 ID 升序。补传按原启动归组，翻页期间新到的早期记录需刷新。可按类型和事件 ID 回访 [Crash](crash-api.md)、[ANR](anr-api.md)、[卡顿](jank-server-api.md)和[内存报告](memory-leak-reports-api.md)详情。

## 错误处理

参数或游标不匹配返回 `400 INVALID_USER_ANALYSIS`，设备摘要格式错误返回 `400 INVALID_DEVICE_ID`。服务实例重启后需重新从首页查询。有效 CSRF 下未登录返回 401，无应用访问权返回 404。超时返回 `408 QUERY_TIMEOUT`，超预算返回 `422 QUERY_RESOURCE_LIMIT`，存储不可用返回 `503 EVENT_STORE_UNAVAILABLE`。任一来源失败时整页失败，可缩短时间窗口或减少类型后重查。
