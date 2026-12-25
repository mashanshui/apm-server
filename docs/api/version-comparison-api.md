# 版本质量对比

[API 目录](README.md) · [应用总览及有效分母](health-overview-api.md) · [问题跟踪 API](issue-tracking-api.md)

以下 GET 路径相对 `/api/v1/apps/{appId}`，需要登录会话和应用查看权限。响应禁止缓存。`/versions` 与 `/versions/compare` 仅查询 ClickHouse；`/versions/compare/issues` 在 ClickHouse 统计分类的基础上，联合 PostgreSQL 读取正式归组问题的处理状态摘要、筛选键集合与已解决修复锚点，并在目标版本窗口内计算修复核验结论，不需要新增客户端事件。

## 请求

| 路径 | 参数 | 结果 |
|---|---|---|
| `/versions` | 必填 from、to，可选 appVersion 精确匹配，sortBy 默认 maxCode，也可选 activeDevices | items 按版本名合并，含 minCode、maxCode、versionCodeCount、buildCount、observedDays 和 summary，missingName 单列缺失版本名 |
| `/versions/compare` | 必填 base、target、baseFrom、baseTo、targetFrom、targetTo | base 和 target 各含汇总与 days，changes 给出目标相对基准的变化 |
| `/versions/compare/issues` | 同上，可选 module、category、trackingStatus、sortBy | items 含双方影响、指纹、分类、理由、样本入口及 `tracking` 处理状态摘要，counts 为分类数，uncomparableEvents 为不可跨版事件数 |

列表和问题页均先排序再分页。page 默认 1，最大 500，每页 20 条。order 默认 desc，可选 asc。问题排序默认 affectedDevices，也支持 events、lastSeenAt。module 默认 all，可选 jvm、native、anr。category 默认 all，允许单一分类或 regression（疑似复现和影响扩大）。

`trackingStatus` 默认 `all`（不按处理状态过滤），还支持 `unhandled`（未处理：`OPEN`、`IN_PROGRESS` 及未建档正式组，即排除 `RESOLVED` 与 `IGNORED`）、`reoccurred`（已解决且目标版本窗口内修复后再现）、`needs_verification`（已解决且目标版本窗口内证据不足待核实）以及单态 `OPEN`、`IN_PROGRESS`、`RESOLVED`、`IGNORED`（严格区分大小写）。处理状态与修复核验筛选均在 ClickHouse 完成原统计分类后执行，不改变任何问题的统计分类口径，并使 `counts`、`total` 与分页结果随筛选联动；非 `all` 筛选自动排除 `uncomparable` 问题（当 `module=native` 且 `trackingStatus!=all` 时直接返回空结果与全零计数）。其中 `reoccurred` 与 `needs_verification` 仅依据目标版本窗口 `[targetFrom, targetTo)` 内的已发布正式事件判定，不受窗口外其他更高版本事件影响。

例如以下请求比较上海时间 2026 年 12 月 12 日起的两个版本。调用时将时间替换为最近 30 个上海自然日内的毫秒值，左闭右开。同期可包含今天截至当前的部分日，异期须等长且均为完整日，按窗口内日序对齐。两个版本名必须不同。

```http
GET /api/v1/apps/{appId}/versions/compare?base=2.0.0&target=2.1.0&baseFrom=1797004800000&baseTo=1797091200000&targetFrom=1797004800000&targetTo=1797091200000
```

## 结果解读

同名跨构建去重安装，异常须匹配原构建的观测。同一安装升级后可出现在两行。partial 表示未完结，generatedAt 为生成时间。absolute 是目标减基准，比例使用百分点。relative 是差值除以基准，零基准返回空和 ZERO_BASE，数据缺失时两种变化均为空并标记 NO_DATA。

仅正式还原的 JVM 和可靠主线程 ANR 按模块、指纹版本及指纹跨版匹配。Native 和临时组归入 uncomparable。每侧模块有效活跃至少 100 台、覆盖至少 50%、覆盖相差不超过 15 个百分点，有异常时正式归组占比至少 90%。目标必须有有效设备命中，基准有事件时也须有有效命中。证据不足为 insufficient。

- 双方均发生时，目标至少影响 5 台，设备影响率至少增加 0.2 个百分点且相对增加至少 50% 才算 worsened，否则为 persistent。
- 基准未发生时，历史从查询当天往前第 29 天的上海零点起算，截止到目标窗口结束时间。版本码顺序、基准间隔覆盖和历史归组须足以判定。更早版命中且中间基准有充分无命中观测为 resurfaced，历史充分且未见旧版命中为 new_in_window。两类均可能因补传和还原改变，不能据此认定曾修复或全历史首次出现。
- `items[].tracking` 返回当前页每条问题的处理状态摘要与目标窗口修复核验（不含备注与变更历史）：
  - 正式归组（`jvm` + `resolved-v1`、`anr` + `anr-v1`）返回 `{ trackable: true, fixVerification, tracked, status, assignee, fixedAppVersion, fixedVersionCode, fixedBuildId, resolvedAt, updatedAt }`；未建档的正式问题默认返回 `tracked: false`、`status: "OPEN"`、`fixVerification.status: "NOT_APPLICABLE"`，其余可选字段为 `null`；`assignee` 结构返回 `{ userId, displayName, active, member }`（已退出应用时 `displayName` 为 `null`）。
  - `fixVerification` 的字段结构、原因码与判定优先级完全复用[问题跟踪 API](issue-tracking-api.md#字段语义)，区别仅在于版本对比固定限定在当前目标版本 `target` 与时间窗 `[targetFrom, targetTo)` 内计算；非 `RESOLVED` 正式组返回 `NOT_APPLICABLE`，绝不因核验结论自动改写人工处理状态或统计分类。
  - 不可跨版本问题（`category: "uncomparable"`，包括 Native、未还原 JVM 与临时/单事件 ANR）固定返回 `{ trackable: false }`，不关联其他版本的处理记录。

## 错误语义

- 参数、枚举（含非法 `trackingStatus`）或窗口不合法返回 `400 INVALID_VERSION_COMPARISON`。
- 满足处理状态或修复核验筛选条件的跟踪键/已解决锚点数量超过 20,000 条，或外部表传输正文超过 4 MiB 时，返回 `422 QUERY_RESOURCE_LIMIT`，禁止静默截断。
- 分析库查询预算超限、ClickHouse 或 PostgreSQL 存储不可用，或筛选与读取当前页摘要期间问题处理状态或已解决修复锚点（`fixedVersionCode`/`fixedBuildId`/`resolvedAt`）发生并发变更导致页面不一致时，返回 `503 VERSION_COMPARISON_UNAVAILABLE`（`retryable: true`），不能按空结果或全量待处理降级展示。
