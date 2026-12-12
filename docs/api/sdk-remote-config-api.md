# SDK 远程配置 API

每个应用维护一份有版本的配置快照，覆盖 Crash、ANR、Jank、FPS、内存峰值与内存泄漏。配置按应用生效。接入方法、客户端缓存和冷启动验证见 [SDK 远程配置接入](../client-integration/sdk-remote-config.md)。

## 控制台管理接口

路径为 `/api/v1/apps/{appId}/sdk-config`，`appId` 为应用 UUID。读取需要有效 Session 和应用成员权限。写入需要应用 `OWNER` 或 `ADMIN`，并按[会话与 CSRF](app-api.md#会话与-csrf)要求提交 `X-XSRF-TOKEN`。

| 方法 | 作用 | 成功响应 |
|---|---|---|
| GET | 读取当前配置 | HTTP 200，返回管理端视图 |
| PUT | 校验并发布完整配置 | HTTP 200，返回新快照，`customized=true`，版本加 1 |
| DELETE | 清除远程覆盖 | HTTP 200，返回默认参数视图，`customized=false`，版本加 1 |

管理端视图包含 `appId`、`version`、`customized`、`config`、`updatedBy`、`updatedAt`、`canEdit`。其中最后修改人是用户 UUID，修改时间使用 ISO 8601，未有记录时两者均为空。从未发布或重置的应用版本为 `0`，返回默认参数视图。重置后保留新版本与修改信息，Android 会在拉取并缓存重置版本后的下一次冷启动使用各宿主的本地配置。

PUT 请求正文直接提交六个模块，没有外层 `config`。可用[完整测试配置 JSON](../examples/sdk-config-test-preset.json)在独立测试应用中验证。

```bash
curl -X PUT 'http://127.0.0.1:8080/api/v1/apps/<应用UUID>/sdk-config' \
  -b '<本机会话Cookie文件>' \
  -H 'X-XSRF-TOKEN: <当前Cookie中的CSRF值>' \
  -H 'Content-Type: application/json' \
  --data-binary @docs/examples/sdk-config-test-preset.json
```

## SDK 配置拉取接口

`GET /ingest/v1/sdk-config` 根据 `X-App-Key` 识别应用，要求 `X-Package-Name` 与该应用绑定的 Android 包名一致。

- HTTP 200 返回 `version`、`customized` 和 `config`。默认态的 `config` 为空，自定义态返回保存的配置对象。
- 响应使用 `Cache-Control: no-cache` 和形如 `ETag: "1"` 的版本标记。客户端可在后续请求发送 `If-None-Match: "1"`。当前版本匹配时返回 HTTP 304，携带当前 ETag，响应体为空。
- 版本只在单个应用内有意义。请求按当前 App Key 和包名完成鉴权后，才比较 ETag。

```bash
curl -i 'http://127.0.0.1:8080/ingest/v1/sdk-config' \
  -H 'X-App-Key: <测试应用AppKey>' \
  -H 'X-Package-Name: com.example.apmtest' \
  -H 'If-None-Match: "1"'
```

## 字段与校验

所有区间含边界，`*Millis` 使用整数毫秒。表中的默认值用于管理端默认视图。只有 `memoryLeak.heapThreshold` 和 `memoryLeak.threadThreshold` 可省略或传 `null`，此时保留宿主本地值。启用 Jank 异步采样时，`asyncSampleIntervalMillis` 必须大于等于 `minSampleIntervalMillis`。Crash 无 `sampleRate`，KOOM 无 `vssSizeThreshold`。未知字段、错误的 JSON 类型、用小数代替整数或越界值都会被拒绝。

| 模块 | 字段 | JSON 类型 | 默认值 | 允许范围 |
|---|---|---|---|---|
| `crash` | `enabled` | 布尔值 | `true` | `true/false` |
| `crash` | `nativeEnabled` | 布尔值 | `true` | `true/false` |
| `crash` | `uploadIntervalMillis` | 整数 | `30000` | `1000..3600000` |
| `crash` | `batchSize` | 整数 | `20` | `1..50` |
| `anr` | `enabled` | 布尔值 | `false` | `true/false` |
| `anr` | `uploadEnabled` | 布尔值 | `false` | `true/false` |
| `anr` | `sampleRate` | 数值 | `1.0` | `0.0..1.0` |
| `anr` | `uploadIntervalMillis` | 整数 | `30000` | `1000..3600000` |
| `jank` | `enabled` | 布尔值 | `true` | `true/false` |
| `jank` | `sampleRate` | 数值 | `1.0` | `0.0..1.0` |
| `jank` | `foregroundOnly` | 布尔值 | `true` | `true/false` |
| `jank` | `enableSyncSampling` | 布尔值 | `true` | `true/false` |
| `jank` | `enableAsyncSampling` | 布尔值 | `false` | `true/false` |
| `jank` | `minSampleIntervalMillis` | 整数 | `10` | `5..60000` |
| `jank` | `asyncSampleIntervalMillis` | 整数 | `50` | `10..60000` |
| `jank` | `enableJniHook` | 布尔值 | `false` | `true/false` |
| `jank` | `enableObjectAllocation` | 布尔值 | `false` | `true/false` |
| `jank` | `enableWakeup` | 布尔值 | `false` | `true/false` |
| `jank` | `enableRusage` | 布尔值 | `false` | `true/false` |
| `jank` | `enableStackCaptureStats` | 布尔值 | `false` | `true/false` |
| `jank` | `uploadIntervalMillis` | 整数 | `30000` | `1000..3600000` |
| `fps` | `enabled` | 布尔值 | `true` | `true/false` |
| `fps` | `sampleRate` | 数值 | `1.0` | `0.0..1.0` |
| `fps` | `snapshotIntervalMillis` | 整数 | `5000` | `1000..300000` |
| `fps` | `uploadIntervalMillis` | 整数 | `30000` | `1000..3600000` |
| `fps` | `batchSize` | 整数 | `20` | `1..50` |
| `memory` | `enabled` | 布尔值 | `true` | `true/false` |
| `memory` | `sampleRate` | 数值 | `1.0` | `0.0..1.0` |
| `memory` | `foregroundSamplingIntervalMillis` | 整数 | `10000` | `1000..300000` |
| `memory` | `backgroundSamplingIntervalMillis` | 整数 | `30000` | `5000..600000` |
| `memory` | `uploadIntervalMillis` | 整数 | `30000` | `1000..3600000` |
| `memory` | `batchSize` | 整数 | `20` | `1..50` |
| `memoryLeak` | `enabled` | 布尔值 | `true` | `true/false` |
| `memoryLeak` | `sampleRate` | 数值 | `1.0` | `0.0..1.0` |
| `memoryLeak` | `enableHprofDumpAnalysis` | 布尔值 | `true` | `true/false` |
| `memoryLeak` | `heapThreshold` | 数值 | `0.9` | `0.5..0.98` |
| `memoryLeak` | `threadThreshold` | 整数 | `50` | `10..2000` |
| `memoryLeak` | `fdThreshold` | 整数 | `300` | `50..4096` |
| `memoryLeak` | `maxOverThresholdCount` | 整数 | `1` | `1..20` |
| `memoryLeak` | `analysisMaxTimesPerVersion` | 整数 | `3` | `1..100` |
| `memoryLeak` | `analysisPeriodPerVersionMillis` | 整数 | `1296000000`（15 天） | `3600000..2147483647` |
| `memoryLeak` | `loopIntervalMillis` | 整数 | `5000` | `1000..300000` |

## 错误响应

| HTTP | 错误 | 适用情况 |
|---|---|---|
| 400 | `INVALID_SDK_CONFIG` | 配置字段缺失、类型错误、越界或联动校验失败。错误体的 `errors` 包含字段路径 `field`、字段错误 `code` 和 `message`。原配置和版本保持原值。 |
| 401 | `AUTH_REQUIRED` / `INVALID_APP_KEY` | 控制台缺少有效 Session，或 SDK 缺少有效 App Key |
| 403 | `FORBIDDEN` / `PACKAGE_NAME_MISMATCH` | 无编辑权限、写入请求 CSRF 校验失败，或 SDK 未提供匹配的包名 |
| 404 | `APP_NOT_FOUND` | 管理端请求的应用不存在或当前用户无权查看 |

正文无法解析、HTTP 方法或媒体类型错误沿用[框架请求错误](request-errors.md)。
