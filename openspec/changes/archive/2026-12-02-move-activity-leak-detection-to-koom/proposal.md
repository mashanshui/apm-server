# 将 Activity 内存泄漏检测迁入 KOOM

## 背景

APM Android SDK 当前自行执行 Activity 弱引用检测，并调用 KOOM 完成堆分析。将两条检测路径集中到 KOOM 后，APM Android SDK 继续提供统一接入和报告上传。

## 变更内容

- KOOM 保留已有内存压力检测，在 `koom-java-leak` 增加可显式开启的 Activity 销毁后弱引用检测。自动触发共享进程级堆转储入口，沿用独立分析进程和报告结构。
- APM 的 `performance-leak` 继续依赖 KOOM，负责初始化 KOOM、管理本组件启动的监控并注册分析结果回调。应用继续使用 APM 全量或独立 Leak 入口。
- 删除 APM 自有的 Activity 监听器、弱引用重检和手动触发 dump 的适配逻辑。启用 Leak 时，APM 通过 KOOM 启用 Activity 检测并接收分析成功的完整 JSON，补充事件元数据后使用原有持久队列上传。
- **破坏性变更**为移除 APM 的 Activity 重检参数。保留 APM 的 Leak 总开关和可用状态，重检参数默认值由 KOOM 管理。

## 能力

### 新增能力

- `android-java-leak-detection` 约定 KOOM 提供给 APM 宿主的双路触发、堆分析及成功报告交付行为。KOOM 是独立仓库和外部制品，其实现单独交付。

### 修改能力

- `modular-sdk-composition` 明确 APM 内部初始化 KOOM 并注册成功回调，检测与分析由 KOOM 实现。
- `modular-sdk-distribution` 明确含 Leak 的 APM 发布产物继续解析 KOOM，精简消费者依赖保持隔离。

## 影响

- APM 的 `android/performance-leak`、`android/performance-sdk`、示例应用、独立消费者和对应测试受影响。
- 外部 KOOM 项目的 `koom-java-leak`、示例和测试需要提供新行为。当前 OpenSpec 变更的实施工作区为 apm-server，KOOM 的实现与制品核验在其独立仓库完成。
- 继续使用既有报告 JSON 结构、`POST /ingest/v1/memory-reports` 的 `metadata` 和 `report` 两个 JSON part、队列恢复与响应处理。HPROF 在 KOOM 侧按本地策略处理。
