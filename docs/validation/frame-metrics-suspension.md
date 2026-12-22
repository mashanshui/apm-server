# FrameMetrics 前台挂起率与查重投影验收

本页汇总 FrameMetrics 前台挂起率（`frame-metrics-v1`）跨端验收及 ClickHouse `020` 指标查重投影验证的核心事实与限制；完整原文与截图追溯见原始归档。

## 跨端验收

- **执行日期与范围**：2026-12-19～2026-12-20，独立 ARM64 模拟器（API 23/24/27/35）、隔离后端与 ClickHouse 26.7.3.19、Chromium 多时区（`UTC`、`America/Los_Angeles`、`Asia/Shanghai`）。
- **模拟器采集与开销**：
  - API 23 不启用采集；API 24/27/35 硬件加速窗口完成主进程采集、子进程不占队列、Activity 往返不提前封存、700 ms 后台确认及混淆构建持久化。
  - 静止页面阻塞 280 ms 未主动绘制得到零挂起；非首绘 `OnDraw` 注入 350 ms 实测 353～367 ms；静止页面 3 秒对比 `gfxinfo` 新增 0 帧，API 27/35 `atrace` 无应用 `doFrame`。
- **真实 SDK 与隔离服务**：
  - 通过回环代理断连后重启恢复，代理解压一次 gzip 批次得到 FPS 与 `frame-metrics-v1`（200 ms 阈值）挂起事件，HTTP 200 且拒绝数为 0；`BatchGzipE2eTest` 直连验证重复确认仅落库 1 行、超限返回 413。
  - 首轮 10 个区间（Android 7.0 / 8.1.0 / 15）三设备日等权均值 253.26 s/h，P50 253.66 s/h，P90/P99 均为 256.69 s/h；孤立历史起点自动重建最近 7 个 UTC 自然日窗口。
- **双算法与跨时区展示**：
  - 隔离渠道 `fixed` 注入 31 天（2026-11-20～2026-12-20）双算法固定明细（`frame-metrics-v1` 1～31 s/h，`suspension-v1` 恒为 0）。三时区 Chromium 均返回 62 个趋势点（`limit=500`），末日提示框显示 `2026-12-20 UTC` 及双算法数值；设备型号下钻保持绝对时间范围与渠道且不夹带算法参数。
- **验证限制**：仅覆盖上述模拟器、单后端实例并发与隔离环境，未测物理真机、长期功耗、多实例并发写入及生产存量物化，未部署至现有 8080 或云端。

## 查重验证

- **环境与数据规模**：隔离 ClickHouse 26.7.3.19，按 `004`、`007` 结构在原始表、FPS 表、挂起表各写入同一应用的 100 万条随机 UUID 历史记录后执行 `020_metric_event_projections.sql`（含 `measurements` 与 `attributes` 扩展字段复测）。
- **查询计划与读数**：
  - 迁移前按应用和新 ID 查原始表需全扫 123/123 粒度、100 万行（约 39 MB，6 ms）。
  - 迁移后 `EXPLAIN indexes=1` 与 `system.query_log` 均命中 `by_app_event` 投影：新 ID / 已有 ID 均读取 1～2/123～124 个粒度、8192～8193 行，原始表扫描约 450 KB～1.05 MB，单次数据库耗时 2～3 ms；压低 `max_rows_to_read=1` 触发 ClickHouse `158 TOO_MANY_ROWS`。
- **升级注意与限制**：`020` 使用 `ADD PROJECTION IF NOT EXISTS`，若存量库存在旧版列清单的 `by_app_event` 需人工核对；部署前须评估历史物化磁盘与 CPU/IO 负载。单次数据库读数不代表端到端延迟或生产容量。

## 原始归档与附件

- [跨端验收原文与双算法趋势图](../../openspec/changes/archive/2026-12-20-add-frame-metrics-suspension/evidence/跨端验收.md)
- [指标查重投影验证原文](../../openspec/changes/archive/2026-12-20-add-frame-metrics-suspension/evidence/查重验证.md)

返回[跨端验收资料](README.md)。
