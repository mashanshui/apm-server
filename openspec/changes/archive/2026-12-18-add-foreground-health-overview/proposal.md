# 第一阶段应用性能总览提案

## Why

CrashReporter 启动时才写 app_start，无法证明用户进入前台或 ANR 监控已经生效。应用首页需要可复算的活跃和稳定性指标，后端也需要先恢复可信的回归基线。

## What Changes

- 修复内存和 Native 子进程测试，建立自动回归入口。
- 聚合 SDK 独立上报主进程启动、前台活跃与有效监控状态，沿用现有鉴权、批次和身份。
- 新增应用总览，提供前台设备、启动、Crash 和 ANR 的趋势、覆盖率及专项入口。保留原 Crash 概述及公式。

## Capabilities

### New Capabilities

- `foreground-health-overview`：从 SDK 观测到应用成员查询及下钻的统一统计。

### Modified Capabilities

无。既有专项页、事件定义及原会话率保持不变。

## Impact

涉及 Android 聚合入口与网络事件、后端接收和独立查询、ClickHouse 新表、Vue 应用入口、自动化测试。需先部署接收端，旧 SDK 无法补建前台历史。无新增外部服务。
