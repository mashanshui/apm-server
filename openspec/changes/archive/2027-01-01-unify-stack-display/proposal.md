# Proposal

## Why

当前前端各模块（JVM Crash、Native Crash、崩溃诊断线程快照、ANR 主线程栈与系统 trace、卡顿采样堆栈）的堆栈展示风格与交互割裂：部分页面使用裸 `<pre>` 或简单 `<ol>` 渲染，缺少行号、业务帧高亮、自动换行开关和系统帧折叠；ANR 虽然支持视图切换但默认显示原文，而 Crash 的 JVM 主堆栈、其他 Java 线程和 Native 关联 Java 栈在后台还原后会覆盖原始栈，导致用户无法对照查看还原前后的堆栈；同时卡顿调用树和火焰图中的文字复制按钮既占空间又与用户预期不符。

为了统一排障体验并让所有堆栈视图向 Crash 堆栈视觉体系靠拢，需要在后端不可变事实表中留存 Crash 家族的原始 Java 栈，并在前端抽象统一的堆栈展示组件，为全部堆栈场景提供一致的「还原后 / 原始」切换、「展开系统堆栈」分段折叠和「自动换行」能力，同时清理卡顿调用树与火焰图中的复制功能。

## What Changes

- **后端（Crash 不可变原始栈留存与详情透出）**：
  - 在 ClickHouse `apm_crash_fact` 新增 `CODEC(ZSTD)` 压缩列，持久保存接收时脱敏后的 JVM 原始异常链、Crash 其他 Java 线程原始帧及 Native 关联 Java 栈原始帧；仅单事件详情查询读取，列表、概览、趋势与聚合查询均不读取。
  - 在 Crash 单事件详情响应（`CrashEventDetailResponse`、`CrashDiagnosticsResponse.OtherThread`、`NativeStack.JavaStack`）中以向后兼容的可选字段返回对应原始栈（历史老事件缺失时为 `null`），不改变既有 `stack` 契约、首次成功固定语义、指纹归组及 MCP/AI 分析兼容性。
  - `InMemoryCrashStateStore` 与 `ClickHouseCrashStateStore` 同步支持原始栈读写及重启 schema 校验。
- **前端（统一堆栈展示组件与跨模块改造）**：
  - 新增统一堆栈展示组件与折叠模型，向现有 Crash 还原堆栈样式靠拢：统一等宽字体、不可选中行号列（`user-select: none`）、业务帧绿底与 `APP` 标高亮，不提供一键复制整段堆栈按钮。
  - 统一工具栏提供三项标准控制：
    1. **还原后 / 原始**切换：存在可用还原结果时默认选中「还原后」；未还原或失败时自动展示「原始」并禁用「还原后」；历史数据无原始栈副本时禁用「原始」并提示原因。
    2. **展开系统堆栈**复选框（默认不勾选）：异常头、`Caused by`、线程头与业务帧永不折叠；连续 3 帧及以上的系统/非业务帧默认折叠中间帧（保留该段首帧与末帧并支持点击局部展开/收起）；勾选后全部展开。
    3. **自动换行**开关：全局统一默认开启，可切换关闭以横向滚动。
  - 将 **JVM Crash 主堆栈**、**Crash 其他 Java 线程快照**、**Native 关联 Java 栈**、**Native 主回溯与 Native 其他线程**（双视角切换：还原后突出函数/源码位置，原始纯展示 `#00 pc ...`；系统库路径帧参与折叠）、**ANR 主线程 Java 栈与系统 trace**（默认切换为「还原后」，系统 trace 按线程分段折叠系统帧）、**卡顿时间线单次采样堆栈**（单份数据无切换，支持样式、展开系统堆栈与自动换行）全部接入统一组件与风格。
- **前端（卡顿复制按钮移除）**：
  - 移除卡顿调用树（`JankCallTree`）每行的「复制方法」与「复制路径」按钮及其复制状态提示。
  - 移除卡顿火焰图（`JankFlameGraph`）底部选中栏的「复制路径」按钮及复制状态提示。

## Capabilities

### New Capabilities

- `unified-stack-viewer`: 跨模块复用的桌面端统一堆栈视图能力，规定堆栈视觉体系（Crash 风格行号与业务帧高亮）、还原后/原始双视角切换及降级语义、连续系统帧默认首尾保留折叠与「展开系统堆栈」开关、以及默认开启的「自动换行」控制。

### Modified Capabilities

- `crash-background-symbolication`: 接收与查询阶段在不可变事实层留存 JVM 主异常链、其他 Java 线程及 Native 关联 Java 栈的脱敏原始帧，并在单事件详情中以可选字段透出，不破坏既有后台符号化终态固定与查询性能边界。
- `crash-frontend`: Crash 主堆栈、诊断其他线程快照、Native 主回溯与关联 Java 栈统一接入统一堆栈展示组件，支持还原后/原始切换（默认还原后）、展开系统堆栈分段折叠与默认开启的自动换行。
- `anr-monitoring-frontend`: ANR 主线程 Java 栈与系统 trace 接入统一堆栈展示样式与控制，有可用还原结果时默认展示「还原后」，系统 trace 按线程分段折叠连续系统帧。
- `jank-monitoring-frontend`: 卡顿时间线单次采样堆栈接入统一堆栈展示样式、展开系统堆栈与自动换行；移除卡顿调用树的「复制方法 / 复制路径」及火焰图选中栏的「复制路径」功能。

## Impact

- **Backend (`backend/`)**:
  - ClickHouse 新增迁移脚本为 `apm_crash_fact` 增加原始栈压缩列；`ClickHouseCrashStateStore` 启动 schema 校验与读写更新；`InMemoryCrashStateStore`、`CrashFact`、`CrashDiagnosticsStorage`、`CrashQueryService` 及 Crash 详情 DTO 更新。
  - 仅影响单事件详情读取和事件接收写入，不影响 Crash 概览/趋势/问题列表/事件列表查询性能、归组指纹、符号化任务调度和 Android SDK 上报协议。
- **Frontend (`frontend/`)**:
  - 新增共享堆栈渲染与折叠工具/组件（如 `UnifiedStackViewer.vue`、`stackCollapse.ts`），重构 `CrashEventDetailView.vue`、`StackTrace.vue`、`DiagnosticThreads.vue`、`NativeCrashPanel.vue`、`NativeFrameList.vue`、`AnrStackPanel.vue`、`JankTimeline.vue`、`JankCallTree.vue`、`JankFlameGraph.vue` 及对应单测。
- **API & Docs**:
  - Crash 详情响应仅新增向后兼容的可选原始栈字段；不涉及破坏性接口变更。归档时通过 `knowledge-sync` 同步 `docs/api/crash-api.md` 及前后端知识库。
