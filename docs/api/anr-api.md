# ANR 上报与查询 API

[返回 API 目录](README.md) · [Android 接入](../client-integration/anr-local-collection.md)

ANR 使用独立事件类型，不计入 Crash 事件。客户端可通过公共批次接收入口上传；网页查询使用登录会话和应用查看权限，不使用 App Key。平台当前的验证与部署边界见[能力状态](../knowledge-base/00-当前实现与验证边界.md)。

## 上报

`POST /ingest/v1/batches` 使用 `X-App-Key`、`application/json` 和 Schema v2 信封。服务端接受普通 JSON 或单层 gzip；编码、公共批次大小、响应和通用错误见[批次传输契约](crash-api.md#内容编码与大小限制)及[上报错误码](crash-error-codes.md)。下面的时间仅为示例，实际请求应使用事件发生时的 Unix 毫秒：

```json
{
  "requestId": "request-example",
  "events": [{
    "schemaVersion": 2,
    "eventId": "anr-example-1",
    "eventType": "anr",
    "occurredAt": 1795564800000,
    "sessionId": "11111111-1111-4111-8111-111111111111",
    "processId": "11111111-1111-4111-8111-111111111111",
    "anonymousDeviceId": "22222222-2222-4222-8222-222222222222",
    "packageName": "com.example.app",
    "appVersion": "1.0",
    "versionCode": 1,
    "buildId": "example-build",
    "environment": "test",
    "channel": "test",
    "osVersion": "35",
    "deviceModel": "example-device",
    "anr": {
      "source": "message_timeout",
      "mainThreadStack": "com.example.Main.run(Main.java:1)",
      "mainThreadStackTruncated": false,
      "anrInfo": {"status": "unavailable", "reason": "not_found", "truncated": false},
      "trace": {"status": "ok", "truncated": false, "source": "art_first_write", "text": "示例 trace 片段"},
      "dispatchTimeline": {
        "status": "ok", "reasons": [], "truncated": false, "capturedAt": 1795564800000,
        "history": [{"type": "long_message", "startOffsetUs": -500000, "endOffsetUs": -200000,
          "wallTimeUs": 300000, "cpuTimeMs": 0, "count": 1, "handler": "com.example.Handler"}],
        "running": {"type": "running", "startOffsetUs": -200000, "wallTimeUs": 200000, "count": 1}
      }
    }
  }]
}
```

`eventId`、`sessionId`、`anonymousDeviceId`、`packageName`、`appVersion`、非负 `versionCode`、`buildId`、`environment`、`channel`、`osVersion` 和 `deviceModel` 为必填；`processId` 必须是 UUID v4。事件发生时间不得早于接收时 30 天，未来时间沿用公共容差。包名必须与凭据绑定的应用一致；`anr` 不能与其他事件专属载荷同时出现。

`anr.source` 为 `message_timeout` 或 `process_error_state`。`mainThreadStackTruncated` 必填；`mainThreadStack`、`message`、`messageWhenMillis`、`foreground`、`cgroup`、`anrInfo`、`trace`、`diagnostics` 和 `dispatchTimeline` 可缺省。文本分区的 `status` 为 `ok`、`partial`、`unavailable` 或 `skipped`，并带 `truncated`；非 `ok` 分区须给出受控 `reason`，有内容的 trace 须标记 `source=art_first_write`。`capturedAt` 为可选的原进程采集时间（Unix 毫秒）。通用现场复用 [Crash 诊断字段](crash-api.md#批量上报)中的日志、内存、文件描述符、进程与设备分区，ANR 不接受 Crash 的线程分区。

服务端按实际 UTF-8 JSON 字节校验：单事件最多 256 KiB，主线程栈 24 KiB、消息和 cgroup 各 4 KiB，`anrInfo` 对象 8 KiB、`trace` 对象 96 KiB、`diagnostics` 对象合计 96 KiB、`dispatchTimeline` 对象 16 KiB；各限制还受单事件总上限约束。HTTP 接收按解压后的原始 JSON 计入空白和转义字节。状态或大小无效会按事件级错误拒绝，合法事件可按公共批次规则继续处理。写入前会执行已有可识别规则的脱敏；它不是对任意敏感信息的完全识别。

### 消息调度分区

`dispatchTimeline` 缺省表示没有该分区；明确不可用与缺省不同。对象要求 `status`、布尔值 `truncated` 和数组 `history`，可选 `reasons`、`capturedAt` 和 `running`。原因不可重复：

| 状态 | 原因及内容约束 |
|---|---|
| `ok` | 无原因，`truncated=false`；允许没有观察到消息 |
| `partial` | 原因为 `coverage_gap`、`record_limit`、`size_limit` 的非空组合；包含后两者时 `truncated=true`，否则为 `false` |
| `unavailable` | 原因为 `not_ready`、`printer_unavailable`、`snapshot_busy`、`interrupted` 的非空组合；历史为空、无执行中消息且未截断 |

`capturedAt` 是 SDK 现场采样的 Unix 毫秒；各记录的 `startOffsetUs`、`endOffsetUs` 是相对该采样点的微秒偏移，历史终点不晚于零。历史最多 100 条，按时间升序且不能重叠，必须与采样前 30 秒窗口相交；跨窗口的记录保留实际起止和耗时。`running` 最多一条且不占历史额度。数值须为安全整数，`count` 非负且不超过 32 位有符号整数上限。

| 记录类型 | 计量及字段 |
|---|---|
| `short_group` | `count` 至少为 1，`wallTimeUs` 是消息执行耗时之和而非起止跨度；无 Handler/Callback |
| `long_message` | `count=1`，耗时与起止跨度相符；可带 `handler`、`callback` |
| `dispatch_gap` | `count=0`，耗时与间隔跨度相符；无 CPU、Handler/Callback |
| `running` | `count=1`，无终点和 CPU，`wallTimeUs` 为开始至采样点的耗时；可带 `handler`、`callback` |

已完成消息的 `cpuTimeMs` 为可选非负整数；`0` 是实测零值，缺省表示未知。`handler`、`callback` 各限制 256 字符并在保存前按诊断规则清理。长消息和间隔阈值分别为超过 200 ms、超过 100 ms；由于纳秒转换为微秒，合法值可能恰好等于边界。详细字段组合和顺序校验见接收测试。分区或事件超限返回 `EVENT_TOO_LARGE`，其他分区结构或计量错误返回 `INVALID_ANR_DIAGNOSTICS`，均只拒绝对应事件且不回显诊断原文。

服务端以应用和事件 ID 为幂等身份，固定首次有效内容；持久化确认后返回 accepted，重复提交返回 duplicate，结果未知或存储不可用按公共可重试语义处理。详情和统计也按该身份去重。客户端应保留原身份和已冻结载荷直至得到有效确认。

## 查询

以下 GET 接口均需网页登录会话和应用查看权限，路径相对于 `/api/v1/apps/{appId}/anrs`。

| 路径 | 返回内容 |
|---|---|
| `/overview` | `appId`、`from`、`to`、发生次数 `eventCount`、去重设备数 `deviceCount`、问题数 `issueCount` |
| `/trend` | `granularity` 和 `points`，每点含 UTC 桶起点 `start`、`eventCount`、桶内去重的 `deviceCount` |
| `/issues` | 全窗口的 `issueCount`、`eventCount`、`deviceCount` 和当前页 `issues` |
| `/events` | `appId`、`from`、`to`、摘要 `events` 和可为空的 `nextCursor` |
| `/events/{eventId}` | 当前 `group`、脱敏原始 `metadata`、`anr` 及两份 Java 还原状态 |

前四个接口共用毫秒精度的 ISO-8601 UTC 时间窗 `[from,to)`，默认最近 24 小时，最长 30 天。可精确筛选 `appVersion`、`osVersion`、`deviceModel`（各最多 128 字符）、`source`（同上报）及 `fingerprint`（64 位小写十六进制）。`timeoutMs` 默认 2000、最大 5000，以服务端配置为准。窗口不超过 48 小时按小时（`hour`），更长按日（`day`）。仅统计窗口内事件，有数据时补齐空桶，无数据时趋势为空、概述三项均为零。

问题行、上报摘要和详情的 `group` 包含 `fingerprint`、`fingerprintVersion`、`status` 及最多 256 字符的 `summary`。同一应用内，原始关键帧仅在相同版本和构建下临时归组（`anr-tmp-v1/temporary`），可靠还原的主线程可跨版本归组（`anr-v1/formal`），无有效帧则按事件独立保留（`anr-single-v1/single`）。还原后归属可变，原事件链接仍有效。指纹由服务端计算，相似调用路径不能证明根因相同。

问题页示例为 `GET /api/v1/apps/{appId}/anrs/issues?page=1&sortBy=eventCount&order=desc`。正整数 `page` 默认 1，每页 20 条。按 `lastSeenAt`（默认）、`eventCount` 或 `affectedDeviceCount` 全局排序，`order` 为 `asc` 或 `desc`（默认），并列按指纹升序。问题行含上述三个指标和 `group`，临时组另含 `appVersion`、`versionCode` 和 `buildId`。超末页保留总量。次数和设备占比分别用全窗口事件数、全窗口去重设备数作分母，跨问题设备可重复。

仅上报页接受 `limit`（默认 50，最大 500，受配置约束）和 `cursor`。按发生时间、事件 ID 双降序，游标绑定应用、时间窗及全部筛选。摘要含 `eventId`、`occurredAt`、`appVersion`、`versionCode`、`buildId`、`deviceModel`、`osVersion`、脱敏的 `anonymousDeviceId`、`source` 和 `group`，不含诊断正文。未知、重复或混用分页参数返回 400（`INVALID_QUERY`），非法排序或非正页码为 `INVALID_SORT`，非法指纹为 `INVALID_FINGERPRINT`，旧游标或条件不匹配为 `INVALID_CURSOR`，须从首页重新查询。

详情的 `metadata` 包含原事件时间、版本、构建和身份，其中匿名设备 ID 为服务端保存的哈希值。`anr` 返回脱敏后的原文与分区状态。`mainThreadJava` 和 `traceJava` 分别包含 `status`、可选 `reason`、`text`、`symbolFileId`、`symbolFileRevision`、`symbolFileSha256`、`processedAt` 和 `retryAt`；状态为 `pending`、`failed`、`partial`、`symbolicated` 或 `not_applicable`。缺少或等待 mapping 时仍可查询原文。trace 的还原只针对可识别 Java 帧，其余线程、锁和 Native 记录保留原文；实际来源按应用、版本和构建选择，详见[符号表 API](symbol-api.md)。详情响应禁止缓存。

时间、来源、分页、超时或游标无效返回 400；事件不存在或无权访问应用时按权限边界返回错误，不泄露其他应用的诊断。查询结果是已接收事件和去重设备数，不是 ANR 率。
