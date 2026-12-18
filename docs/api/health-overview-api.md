# 应用总览与前台观测

[API 目录](README.md) · [Android 接入](../client-integration/README.md#前台活跃与监控覆盖)

## 接收

`POST /ingest/v1/batches` 沿用 App Key、批次鉴权、包名校验和逐条确认。v2 信封中的单条合成样例如下。联调时更新发生时间，每条新事件分配独立 UUID v4，重传保留原事件。

```json
{
  "schemaVersion": 2, "eventType": "health_observation",
  "eventId": "11111111-1111-4111-8111-111111111111", "occurredAt": 1797523200000,
  "sessionId": "22222222-2222-4222-8222-222222222222",
  "processId": "22222222-2222-4222-8222-222222222222",
  "anonymousDeviceId": "33333333-3333-4333-8333-333333333333",
  "packageName": "com.example.app", "appVersion": "1.0", "versionCode": 1,
  "buildId": "sample", "environment": "test", "channel": "main",
  "osVersion": "35", "deviceModel": "test",
  "health": {"kind":"foreground","jvm":"enabled","native":"failed","anr":"sampled_out"}
}
```

主进程 sessionId 与 processId 相等，二者和匿名安装 ID 都是 UUID v4。kind 取 start 或 foreground。三项状态均必填，各取 disabled（关闭）、sampled_out（未采样）、failed（安装失败）或 enabled（生效）。不得携带其他专项载荷、业务账号或非空自定义属性和测量值。非法观测可返回 INVALID_HEALTH。发生时间距接收已满 30 天或超出允许的未来偏差时拒绝。按应用及事件 ID 去重，保留首次快照，分析表仅保存安装摘要。

## 成员查询

ClickHouse 模式下，应用成员调用 `GET /api/v1/apps/{appId}/health-overview?from=1797523200000&to=1797609600000&appVersion=1.0`。日期示例需随当前窗口平移。Unix 毫秒左闭右开，Asia/Shanghai 最近 30 个自然日内，起点为零点，终点为零点或今天截至当前的时刻。可选 appVersion 精确匹配，非空且最多 256 个字符。非法窗口或未知参数返回 400 INVALID_HEALTH_RANGE，无查看权限拒绝访问，查询超限或存储失败返回 503 HEALTH_UNAVAILABLE，可稍后重试。

响应包含 from、to、zone、generatedAt、summary 和 days。区间与逐日桶都有 from、to、partial、activeDevices、startedDevices、starts 和 metrics。活跃与启动设备按安装分别去重，启动按主进程启动身份计数。区间活跃取每日设备并集。持续可见跨日增加当日活跃，启动仍归原日。

metrics 下 crash、jvm、native、anr 各含以下字段。

| 字段 | 口径 |
|---|---|
| events、matchedEvents、unmatchedEvents | 全部异常、匹配有效活跃观测的异常及差额。Crash 仅计致命事件 |
| states | 按四种状态分别去重的活跃设备，同一设备可跨状态，不能求和 |
| coverage | 有效活跃设备 / 所有活跃设备 |
| deviceRate | 同日可见后发生对应异常的有效设备 / 有效活跃设备 |
| startRate | 同日启动后发生对应异常的有效启动 / 有效启动 |

关联要求应用、安装、主进程会话、构建、版本名和版本码一致。可见后转入后台仍可命中。综合 Crash 要求 JVM 和 Native 同时生效，任一发生致命异常即命中。无崩溃活跃设备率为 1 减综合设备率。旧版 app_start 不补造观测，[Crash 专项](crash-api.md)保留原会话口径。

三种比例均返回 numerator、denominator、value、status。无数据为 no_data，有数据但分母为零为 denominator_insufficient，二者 value 均为 null。有分母时为 ok，value 为 0～1 的比例，零命中返回 0。
