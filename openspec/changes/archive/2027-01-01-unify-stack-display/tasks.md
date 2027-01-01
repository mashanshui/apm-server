# Tasks

## 1. 后端：Crash 不可变原始栈持久化与详情透出

- [x] 1.1 新增 ClickHouse 迁移脚本 `backend/src/main/resources/db/clickhouse/022_crash_raw_stacks.sql`，在 `apm_crash_fact` 添加 `raw_stack_payload` 和 `raw_thread_stacks_payload`（`DEFAULT '' CODEC(ZSTD)`），同步更新 `ClickHouseCrashStateStore.requireCurrentSchema()` 启动列校验；通过后端数据库 schema/迁移相关测试验证新列校验与幂等执行。
- [x] 1.2 更新 `CrashFact`、`CrashDiagnosticsStorage`、`ClickHouseCrashStateStore`、`InMemoryCrashStateStore` 及接收服务，在事件接收时于事实层持久保存脱敏后的 JVM 原始异常链、Crash 其他 Java 线程原始帧及 Native 关联 Java 栈原始帧，确保概览/趋势/问题与事件列表查询不读取新列且幂等重试与 `capture_sha256` 校验不受破坏；运行对应接收与存储单元测试验证通过。
- [x] 1.3 更新 `CrashEventDetailResponse`、`CrashDiagnosticsResponse.OtherThread`、`NativeStack.JavaStack` 与 `CrashQueryService`，以向后兼容的可选字段（`rawStack`、`rawFrames`）透出不可变原始栈（历史空列返回 `null`，未还原事件保留可用原始栈）；补充 JVM 已还原对照、辅助 Java 线程原始帧、Native 关联 Java 栈原始帧及历史无原始副本事件的后端测试，运行 `bash backend/gradlew -p backend test` 验证通过。

## 2. 前端：统一堆栈折叠模型与共享组件

- [x] 2.1 新增前端堆栈解析与分段折叠工具（如 `frontend/src/utils/stackCollapse.ts`），支持 JVM 原始链、Java Retrace 文本、ANR 系统 trace（按线程分段保留线程头与元信息）、卡顿采样帧及 Native 回溯帧（按 `/system/`、`/apex/`、`/vendor/` 判定系统库帧）的行分类与连续 ≥ 3 帧系统帧首尾保留折叠算法；编写单元测试覆盖全系统帧、多层 `Caused by`、多线程 trace、局部与全局展开切换并运行 `npm --prefix frontend run test` 验证通过。
- [x] 2.2 新增共享堆栈组件 `frontend/src/components/UnifiedStackViewer.vue` 及配套样式（向 Crash 风格靠拢：等宽字体、不可选中行号列与 `APP` 标、业务帧绿底高亮、不提供一键复制整段堆栈按钮），实现「还原后 / 原始」切换及降级禁用提示、「展开系统堆栈」全局与局部展开联动以及默认开启的「自动换行」切换；编写组件单元测试验证交互与无障碍语义并运行测试通过。

## 3. 前端：Crash 与 Native 详情堆栈统一改造

- [x] 3.1 更新 `frontend/src/types/crash.ts` 和 `frontend/src/types/crashDiagnostics.ts` 增加可选 `rawStack` / `rawFrames` 字段，将 `CrashEventDetailView.vue` 和 `StackTrace.vue` 的 JVM 主堆栈改造为接入 `UnifiedStackViewer`（已还原默认「还原后」、支持切换「原始」、历史无副本时「原始」置灰提示、支持展开系统堆栈与默认开启自动换行）；更新并运行 `StackTrace.test.ts` 及 Crash 详情相关测试验证通过。
- [x] 3.2 将 `DiagnosticThreads.vue`（其他 Java 线程快照）和 `NativeCrashPanel.vue`（Native 关联 Java 栈）接入 `UnifiedStackViewer`，支持「还原后 / 原始」切换、系统帧分段折叠与默认开启的「自动换行」，保留既有状态、修订号与上传入口；更新并运行 `DiagnosticThreads.test.ts` 与 `NativeCrashPanel.test.ts` 验证通过。
- [x] 3.3 改造 `NativeFrameList.vue`（服务于 Native 主回溯与 Native 其他线程），统一顶栏控制与 Crash 风格行号样式，提供「还原后 / 原始」双视角切换（还原后突出已还原函数与源码位置及完整内联链，未还原帧回退 `#index pc ...` 与原因；原始纯净展示全部物理帧 `#index pc ...`）、系统库帧连续段折叠（「展开系统堆栈」）与默认开启的「自动换行」；更新并运行 Native 堆栈相关测试验证通过。

## 4. 前端：ANR 与卡顿堆栈统一改造及复制按钮清理

- [x] 4.1 改造 `AnrStackPanel.vue` 与 `AnrEventDetailView.vue`（透传应用 `packageName`），接入 `UnifiedStackViewer`，使有可用还原结果时默认展示「还原后」、支持切换「原始」、支持「展开系统堆栈」（系统 trace 按线程分段折叠）与默认开启「自动换行」，切换事件时重置视图状态；更新并运行 `AnrStackPanel.test.ts` 及 ANR 详情测试验证通过。
- [x] 4.2 改造 `JankTimeline.vue` 单次采样堆栈接入 `UnifiedStackViewer` 风格（行号、业务帧高亮、展开系统堆栈、默认开启自动换行，无还原/原始切换）；移除 `JankCallTree.vue` 的「复制方法 / 复制路径」按钮和 `JankFlameGraph.vue` 的「复制路径」按钮及其复制反馈状态；更新并运行 `JankTimeline.test.ts`、`JankCallTree.test.ts`、`JankFlameGraph.test.ts` 验证通过。

## 5. 跨端集成校验

- [x] 5.1 执行全量自动化校验：`bash backend/gradlew -p backend test`、`npm --prefix frontend run type-check`、`npm --prefix frontend run test` 与 `npm --prefix frontend run build`，确认全部通过无回归。
- [x] 5.2 在浏览器中核对 Crash（JVM 主栈、其他线程、Native 主回溯与关联 Java 栈）、ANR（主线程栈与系统 trace）及卡顿（时间线采样堆栈、调用树、火焰图）页面的视觉一致性、折叠交互、双视角切换、自动换行及纯文本拖选复制效果。

## Workflow follow-up

- 实现并验收完成后，归档 `unify-stack-display` 变更并通过生命周期动作触发 `$knowledge-sync` 同步 `docs/api/crash-api.md` 及前后端知识库。
