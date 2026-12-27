# 内存泄漏报告 API

本文描述当前内存异常报告的接收和查询接口。客户端使用 `X-App-Key` 上报；网页查询使用登录 Session 和应用成员权限。服务端提供报告列表和详情查询；`hprof` 只受限保存，不解析，也不提供附件下载入口。

## 上报报告

```http
POST /ingest/v1/memory-reports
Content-Type: multipart/form-data
X-App-Key: <应用上报 Key>
```

请求必须包含两个文件 part，并可选包含第三个文件 part：

| part | Content-Type | 必填 | 内容 |
|---|---|---:|---|
| `metadata` | `application/json` | 是 | 统一事件 JSON 参数，不包含 `report` 对象 |
| `report` | `application/json` | 是 | SDK 生成的完整 `hprof.json` 内容 |
| `hprof` | `application/octet-stream` | 否 | 原始 HPROF 文件，只保存、不解析 |

`metadata` 示例：

```json
{
  "schemaVersion": 1,
  "eventId": "00000000-0000-4000-8000-000000000001",
  "occurredAt": 1780000000000,
  "packageName": "com.example.memoryleak",
  "appVersion": "1.0.0",
  "versionCode": 1,
  "anonymousDeviceId": "device-hash",
  "processId": "11111111-1111-4111-8111-111111111111",
  "processName": "com.example.memoryleak"
}
```

`report` 文件的 JSON 根对象示例：

```json
{
  "runningInfo": { "buildModel": "Test phone", "sdkInt": "33" },
  "gcPaths": [],
  "classInfos": [],
  "leakObjects": []
}
```

`metadata` 必须包含 `schemaVersion=1`、UUID `eventId`、Unix 毫秒 `occurredAt`、`packageName`、`appVersion`、非负整数 `versionCode`、`anonymousDeviceId`、UUID v4 `processId` 和 `processName`；可选 `sessionId`、`buildId`、`environment`、`channel`。metadata 不允许出现 `report` 或未知外层字段。缺失、空值、数值 PID 和非 v4 的 `processId` 返回永久的 `INVALID_MEMORY_LEAK_REPORT`；服务端不会用可选 `sessionId` 补值。

`report` 必须包含 `runningInfo` 对象和 `gcPaths`、`classInfos`、`leakObjects` 数组。GC 路径要求 `signature`、`gcRoot`、`leakReason`、正整数 `instanceCount` 和非空 `path`；节点要求 `reference`、`referenceType`。`classInfos.instanceCount`、`leakObjects.size` 可用十进制数字字符串或整数，`objectId` 按字符串保存。未知的报告内部字段会在大小限制内保留；文件名不参与解析或存储路径。

使用 curl 时，两个 JSON 文件和可选 HPROF 可以这样组合：

```bash
curl -X POST "https://example.invalid/ingest/v1/memory-reports" \
  -H "X-App-Key: <应用上报 Key>" \
  -F "metadata=@metadata.json;type=application/json" \
  -F "report=@hprof.json;type=application/json" \
  -F "hprof=@sample.hprof;type=application/octet-stream"
```

服务端限制默认值为 metadata 2 MiB、report 文件 2 MiB、HPROF 256 MiB、总请求 260 MiB、JSON 深度 32、数组 1000 项、单条引用链 256 节点、字符串 16 KiB。请求不支持压缩；无 `Content-Length` 时仍按流读取限制。纯 `application/json` 请求不再支持。

上述大小是报告业务校验上限。当前 Spring multipart 与 Compose 默认单文件 `256MB`、总请求 `260MB`；调整业务上限时需同步配置 `APM_MULTIPART_MAX_FILE_SIZE`、`APM_MULTIPART_MAX_REQUEST_SIZE`，为 multipart 边界预留空间并核对网关的 `260m` 请求上限。配置细节见[后端运行说明](../../backend/docs/knowledge-base/05-构建配置与本地运行.md#android-符号表与二进制堆栈解析配置)。报告解析器对 metadata 的 `anonymousDeviceId` 使用部署级加盐 SHA-256，去除可选启动 ID 的首尾空白，内容幂等摘要仍按规范化原始输入计算。受限 report 原始 JSON 不执行文本模式脱敏；客户端应提供匿名随机标识及不含个人信息的诊断内容。

成功响应（HTTP 200）：

```json
{
  "eventId": "00000000-0000-4000-8000-000000000001",
  "status": "accepted",
  "issueCount": 0,
  "attachmentStatus": "absent"
}
```

`status` 为 `accepted` 或相同内容重试时的 `duplicate`；`issueCount` 是该报告去重后的全部 `signature` 数量（上报接收与持久化不按 `leakReason` 裁剪路径，后续问题与趋势查询再按受追踪类型过滤）；`attachmentStatus` 只表示可选 HPROF 是否已经保存，为 `absent` 或 `stored`。服务端先保存声明的 HPROF，再保存报告事实，成功响应不会表示 HPROF 已经解析。

### 错误与重试

| HTTP/错误码 | 语义 | 客户端处理 |
|---|---|---|
| 400 `INVALID_MEMORY_LEAK_REPORT` | metadata、report 结构、数字、缺少 part 或限制校验失败 | 修正内容后再生成新报告 |
| 401 `INVALID_APP_KEY` | Key 无效 | 停止重试并重新配置应用 |
| 403 `PACKAGE_NAME_MISMATCH` | 包名与 Key 绑定不一致 | 停止重试 |
| 409 `EVENT_ID_CONFLICT` | 同一 `eventId` 的 metadata、report 或 HPROF 摘要变化 | 保留原事件，人工排查，不覆盖服务端事实 |
| 413 `PAYLOAD_TOO_LARGE` | metadata、report、HPROF 或总请求超过限制 | 缩小内容后使用新事件 ID |
| 415 `UNSUPPORTED_MEDIA_TYPE` | 请求不是 multipart、JSON part 媒体类型不正确或压缩请求不支持 | 按 multipart 约定重发 |
| 503 `EVENT_STORE_UNAVAILABLE` / `ATTACHMENT_STORE_UNAVAILABLE` | 存储暂时不可用 | 保留原 metadata、report、HPROF 和原 `eventId`，按 `Retry-After` 重试 |

报告默认保留 90 天，HPROF 附件默认保留 7 天；24 小时以上的临时或孤立文件由后台清理。只有带 HPROF 的请求依赖附件目录可写；仅上传 metadata 和 report 文件时不依赖该目录。

## 问题列表

```http
GET /api/v1/apps/{appId}/memory-leaks/issues
```

列表和详情中的 `anonymousDeviceId` 为设备摘要，可直接用于[用户分析](user-analysis-api.md)的 `deviceId`。报告查询的非空 `anonymousDeviceId` 仅接受 64 位十六进制摘要，忽略大小写，格式错误返回 `400 INVALID_DEVICE_ID`。

版本、机型和进程名沿用[峰值查询的精确匹配规则](memory-metrics-api.md#高峰值运行)。

公共筛选参数：`from`、`to`（ISO-8601，UTC 左闭右开，默认最近 24 小时，最长 31 天）、`appVersion`、`deviceModel`、`processName`、`scene`、`manufacturer`、`sdkInt`、`dumpReason`、`anonymousDeviceId`、`signature` 和 `keyword`。除 `keyword` 对类名、引用、GC Root、原因和 signature 做字面子串匹配外，其余为精确匹配。

`dumpReason` 使用报告 `runningInfo.dumpReason` 的原值精确筛选，不是服务端固定枚举。当前 KOOM 路径中可见的示例包括 `activity_retained`、`reason_thread_oom`、`reason_fd_oom`、`reason_heap_oom`、`reason_lmk_oom`、`reason_fast_huge_high_watermark` 和 `reason_fast_huge_delta`；其他来源或版本仍以实际报告为准。

问题端点还支持 `page`（默认 1，合法范围 1～2147483647，超出返回 400）、`pageSize`（默认 20，最大 100）、`sort=occurrences|affectedDevices|lastOccurredAt` 和 `order=asc|desc`。默认按发生次数降序，并以 signature 稳定排序。

响应包含 `total`、`totalOccurrences`、`totalAffectedDevices`、`dataSource` 和 `items`。每项包含 signature、最新报告的 `leakClass`/`leakReason`/`gcRoot`/完整 `path`、最近发生时间、发生次数及占比、影响设备数及占比和去重版本集合。发生次数按 `(eventId, signature)` 计一次，`instanceCount` 不加权；仅 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak`（大小写敏感）的路径计入泄漏问题、占比分母与趋势统计，空 `gcPaths` 报告或仅含其他 `leakReason`（如 `Primitive Array Size Over Threshold`、`Object Array Size Over Threshold`、`Bitmap Size Over Threshold`）的报告会完整保存但不进入泄漏问题统计。


2026-10-04 查询已下推至 ClickHouse `FINAL` 报告事实：先展开 `gc_paths_json`、限定 `leakReason IN ('Activity Leak','Fragment Leak')` 并按筛选条件匹配路径后按每报告每 signature 去重，再聚合、排序和分页；不读取 `report_json`。一条查询返回全范围分母和当前页，超过末页仍保留总计并返回空 items；偏移使用 long。最大 occurredAt 相同的报告按 eventId 字符串升序选完整代表路径，版本集合按字符串升序去重；引用链/版本不会截断。

keyword 使用大小写敏感字面子串，单引号、反斜杠、百分号、下划线和方括号没有通配符或 SQL 含义。报告维度和路径筛选均先于分母计算。服务端复用默认 2000 ms、扫描 500 万行/512 MiB、数据库内存 256 MiB、正文 8 MiB 的预算，无需客户端传入新参数。超时返回 `408 QUERY_TIMEOUT`，超限返回 `422 QUERY_RESOURCE_LIMIT`，存储错误返回可重试 `503 EVENT_STORE_UNAVAILABLE`；完整路径或 versions 超限也明确失败。万份报告合成证据见[查询验收](../../backend/docs/knowledge-base/backend-api-query-validation.md)。

## 趋势

```http
GET /api/v1/apps/{appId}/memory-leaks/trend?interval=5m|hour|day
```

趋势只接受公共筛选和 `interval`，沿用与问题列表相同的路径口径（仅统计 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 的路径），最多返回 2000 个 UTC 桶；空桶返回零。每个点包含 `bucketStart`、`occurrenceCount` 和 `affectedDeviceCount`。不同桶的设备数不能相加作为总设备数。

## 报告列表

```http
GET /api/v1/apps/{appId}/memory-leaks/reports
GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports
```

应用级列表接受问题列表的公共筛选以及 `page`、`pageSize`；问题下的列表由路径提供 `signature`，查询参数不得重复提供该字段。两者默认 `page=1`、`pageSize=20`，页码最大 2147483647、每页最大 100；不接受问题列表的 `sort`、`order`。报告按 `occurredAt` 降序、相同时按 `eventId` 的 UUID 顺序升序。超过末页返回空 `items` 并保留总数。

应用级列表不按 `Activity Leak`/`Fragment Leak` 过滤报告或路径：未指定 `signature` 和 `keyword` 时包含无引用链及全部类型的报告；指定任一项时在报告的全部路径上匹配，支持按大数组、大图等非组件泄漏路径的 `signature`/`keyword` 检索。问题下的报告列表仅返回存在匹配该 `signature` 且 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 路径的报告，仅对应其他 `leakReason` 的签名返回空 `items` 与 `total=0`；同一报告含多条匹配路径时只返回一次。`keyword` 与其他公共筛选继续沿用问题列表的匹配规则。

两个端点的响应包含 `appId`、时间范围 `from`/`to`、`total`、`page`、`pageSize`、`items`、`status`（`ok` 或 `no_data`）和 `dataSource`。列表项只含以下标量字段，缺失值为 `null`：

| 字段 | 含义 |
|---|---|
| `eventId`、`occurredAt` | 报告事件 ID 与发生时间 |
| `appVersion`、`versionCode` | 应用版本与版本号 |
| `deviceModel`、`manufacturer`、`sdkInt` | 设备型号、厂商与 Android SDK 版本 |
| `scene`、`dumpReason` | 页面或场景、SDK 报告的触发原因 |
| `processName`、`anonymousDeviceId` | 进程名与设备 ID |

列表不返回 `report` 或 HPROF 信息，筛选、去重、排序和分页由存储层执行，沿用问题查询的资源预算及 `408`、`422`、`503` 错误语义。无效筛选、未知参数或非法分页返回 `400 INVALID_FILTER`。

问题列表的路径签名须作为**单个路径段**按 UTF-8 百分号编码，例如签名中的 `/` 写为 `%2F`、`%` 写为 `%25`；服务端按单次解码的字面值查询。签名恰为 `.`、`..` 或包含空字符时，详情路径暂不支持；原有报告上报和保存规则不变。默认签名上限为 16 KiB UTF-8，代理及后端的请求头上限也会影响可传输长度。

## 报告详情

```http
GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId}
```

详情按应用和事件 ID 查询，返回列表项字段以及 `receivedAt`、`packageName`、`sessionId`、`processId`、`buildId`、`environment`、`channel`、`paths` 和 `report`。`paths` 按报告原顺序完整返回所有已解析路径（不按 `leakReason` 隐藏大数组、大图等路径），每项包含 `signature`、`gcRoot`、`leakReason`、`instanceCount` 和 `path`；`report` 是保留未知字段的已接收 JSON 对象，无引用链时 `paths` 为空数组。详情不返回附件路径、摘要、大小或下载入口。

`anonymousDeviceId`、`sessionId`、`processId` 分别用于展示设备 ID、启动 ID 和进程 ID；进程名由 `processName` 单独提供。`processId` 是 SDK 的进程实例 UUID，而非系统 PID。历史记录缺失 `processId` 时返回 `null`，不会从 `sessionId` 补造。

非法 `eventId` 返回 `400 INVALID_FILTER`；报告不存在、属于其他应用或当前用户无应用查看权限时返回 404，避免泄露其他应用的报告。每次授权读取一份完整报告，超时返回 408 QUERY_TIMEOUT，扫描、内存或响应超限返回 422 QUERY_RESOURCE_LIMIT，存储不可用返回 503 EVENT_STORE_UNAVAILABLE。失败时不返回截断正文。

## 明确未提供

当前不解析 HPROF，不计算 retained size、泄漏字节、复现率或用户数，不提供附件下载或 HPROF 解析入口。报告详情中的对象 size 保留 SDK 原值，不按内存字节换算。

客户端构造、队列和重试步骤见[内存泄漏报告客户端接入](../client-integration/memory-leak-reports.md)。

趋势桶按 UTC 起点补零；包含部分末桶时也计一桶。超过 2000 桶在访问存储前返回 400，不把失败显示为空趋势。本轮没有修改报告上传字段、multipart、队列、HPROF 保存和重试。
