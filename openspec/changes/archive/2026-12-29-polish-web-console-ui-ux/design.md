# Design

## Context

本次变更针对 `frontend/`（Vue 3 + TypeScript + Vite + ECharts）全站 UI/UX 开展统一打磨，动机与巡检发现详见 `proposal.md`。当前前端全部基于 `src/style.css` 定义的浅色精密遥测变量（`Precision Telemetry Bench`）运行，无第三方 UI 组件库依赖，但经多轮迭代后形成了 34 个 `.vue` 文件共 346 处硬编码色值、多套快捷时间切换写法、以及不同模块在对比度、控件边框、滚动容器、图表刻度和详情页信息权重上的显著割裂。

## Goals / Non-Goals

**Goals:**
- 在不改变任何后端 HTTP 接口契约、URL 查询参数语义、权限边界与现有自动化业务断言的前提下，完成全站视觉体系、可访问性（WCAG 2.1 AA）、图表可读性与高频排障首屏体验的统一升级。
- 将全站公共视觉问题收敛到共享样式与少量通用组件/格式化工具（`style.css`、`chartTheme.ts`、`format.ts`、`TimeRangeBar.vue`、`AppSelect.vue`），减少各页面重复样式。
- 确保改造后在 `1140 / 1280 / 1440 / 1920` 桌面宽度下零横向溢出，并通过全部前端 `typecheck`、`test`、`build` 及浏览器复检。

**Non-Goals:**
- 不引入第三方 UI 框架（如 Element Plus、Ant Design Vue 或 Tailwind CSS），保持现有纯 CSS 变量 + Scoped CSS 轻量架构。
- 不做移动端/平板端响应式导航折叠重构（沿用桌面端 ≥1280px 主验收范围，仅优化登录页 `< 1024px` 表单首屏可见性）。
- 不新增后端接口、不改变字段契约、不新增暗色主题切换（保持现有深侧栏 + 浅主工作区体系）。

## Decisions

### 1. Crash / ANR 详情页「问题处理」面板：默认紧凑摘要条 + 行内展开表单
- **决策**：重构 `IssueTrackingPanel.vue`，默认渲染约 52–64px 高的紧凑摘要条，始终直接可见：人工处理状态徽章、修复核验徽章（若为 `REOCCURRED` 或 `NEEDS_VERIFICATION`，紧随展示一行醒目核验警示条、命中样本直达链接及有写权限成员的「确认重开」按钮）、负责人、修复版本摘要，以及「编辑处理」按钮（有写权限时）与非空变更历史计数。点击「编辑处理」后在**当前卡片行内平滑展开**完整表单（状态、负责人、修复版本/版本码/构建标识、备注、保存与取消按钮）；保存成功或取消后收拢回摘要态，若发生 `409` 并发冲突则保持展开态与草稿不丢失。
- **权衡与备选方案**：曾对比「右侧抽屉」与「行内展开表单」。选择**行内展开表单**，因为无需额外维护抽屉焦点陷阱/遮罩层，且展开时用户仍可直接对照下方堆栈与设备版本信息（含「带入当前样本版本」一键回填），与现有组件测试结构最兼容。

### 2. 挂起率趋势图多算法展示：默认单一主算法 + 显式切换器
- **决策**：在 `JankMetricTrendChart.vue` / `JankMetricsView.vue` 中，当 `metric === 'suspension_rate'` 且返回点包含多个 `algorithmVersion`（且筛选栏未显式限定单一算法）时，默认仅渲染单一主算法的 4 条分位曲线（优先选择 `frame-metrics-v1`，若响应中不存在则取首个可用算法）。在趋势图标题区右侧提供分段切换器（各可用算法按钮 + 「全部对比」选项），切换仅作用于前端可见序列，不重发接口请求。当用户选择「全部对比」时，不同算法使用实线 vs 虚线区分。
- **权衡与备选方案**：曾对比「默认只展示单一分位（如 P90）对比双算法」与「默认只选单一主算法展示完整 4 分位」。选择**默认只选单一主算法并保留切换**，既能完整保留单算法的均值/P50/P90/P99 分布特征（≤ 4 条线、零图例分页、零撞色），又能通过一次点击切换至另一算法或双算法对比。

### 3. 全站设计底座与对比度/可访问性收敛
- **色彩对比度（WCAG 2.1 AA）**：
  - `--muted` 由 `#64748b` 调整为 `#526277`（在 `--page-bg` `#f2f4f7` 上对比度由 4.32:1 提升至 ~5.7:1）。
  - `--warning` 由 `#b4690e` 调整为 `#9a570a`（在 `--warning-soft` `#fff8eb` 上对比度由 4.00:1 提升至 ~5.1:1）。
  - 输入框 placeholder 颜色由 `#94a3b8` 调整为 `#6b7a90`（白底对比度提升至 ~4.3:1）。
- **无障碍与防遮挡**：
  - 在 `AppLayout.vue` 最顶部添加 `<a class="skip-link" href="#main-content">跳到主内容</a>`，并为 `<div id="main-content" class="page-container" tabindex="-1">` 提供跳转目标。
  - 在 `html` 设置 `scroll-padding-top: 72px`，消除 56px 吸顶顶栏遮挡 ANR 调度时序 tab 或键盘聚焦元素的问题。
  - 移除 `AppLayout.vue` 侧栏底部静态写死的 `服务运行正常` 绿点，替换为诚实的静态元信息（如 `Android APM · 桌面控制台`）。
- **统一控件与中文映射**：
  - 封装零第三方依赖的通用自定义下拉组件 `src/components/AppSelect.vue`（方案 A 精密线性样式，支持 `Teleport` 防遮挡、键盘无障碍导航、四档高度及隐藏同步代理），全站替换全部 24 处原生 `<select>`，彻底消除浏览器原生弹出菜单样式割裂与双箭头问题；同时在 `style.css` 统一 `input`、`textarea` 及 `input[type="checkbox"]` 外观与同行按钮高度对齐（`32/34/36/38px`）。
  - 在 `src/utils/format.ts` 集中维护中文映射工具：`formatAppRole()`（所有者/管理员/开发者/查看者）、`formatDataSource()`（ClickHouse / 内存联调）、`formatMetricDimension()`（页面场景/设备型号/应用版本等）、`formatMetricStatus()`（正常/无数据等）、`formatTokenStatus()`（生效中/已过期/已撤销）、`formatDurationHint(ms)`（毫秒人读换算）以及补零日期格式化。

### 4. 统一快捷时间条与崩溃概述布局收敛
- **决策**：新增轻量复用组件 `src/components/TimeRangeBar.vue`（左对齐紧凑分段胶囊，支持 `aria-pressed` 激活态），统一接入应用总览、崩溃概述/列表、ANR 概述/列表、卡顿概述/列表、内存概述/峰值/泄漏页面。手动编辑起止时间与任何预设不匹配时自动清除激活态，不影响毫秒精度与既有 `localRange` 校验。
- **崩溃概述去噪**：将 `CrashOverviewView.vue` 的 `趋势粒度` 移入 `TrendChart` 卡片右上角，移除右侧低密度 `统计状态` 卡片（将口径与分母说明合并至趋势图副标题/状态徽章），与 ANR/卡顿概述统一为全宽趋势图。

### 5. 图表可读性、类名防断词与模块专项升级
- **内存 MiB 整数刻度与双图对齐**：`MemoryMetricTrendChart.vue` 与 `MemoryOverviewView.vue` 将后端返回的字节值先转换为 `Number((bytes / 1048576).toFixed(2))` 再传入 ECharts `series.data`，由 ECharts 自动生成规整的整数 MiB 刻度；`MemoryMetricsView.vue` 默认 `percentile` 改为 `'p95'`（URL 未指定时）且点击 `MemoryMetricSummary` 的分位卡片可联动切换趋势分位；`MemoryOverviewView.vue` 为两张并排图表卡片设置统一头部高度，确保左右绘图区水平齐平。
- **ECharts 公共主题增强**：`chartTheme.ts` 读取 `window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches` 统一注入 `animation` 开关，并增大 `grid.top` 防止 Y 轴名称与图例重叠；多系列折线图除色相外自动搭配实线/虚线或不同 symbol 形状。
- **长类名防拦腰断词**：对 FPS 多维表、卡顿详情、用户分析等场景中的全限定 Android 类名，采用「主行短类名 + 次行浅灰包名」或按 `.` 插入 `<wbr>` 软断行机会 + 合理首列 `min-width`，替代生硬的窄列 `overflow-wrap: anywhere`；`JankFlameGraph.vue` 按节点宽度动态估算最大字符数补 `…`。
- **详情页统一滚动与返回**：移除 `CrashEventDetailView.vue` 右栏固定高度内部滚动条，与 `AnrEventDetailView.vue` 统一为左栏吸顶滚动 + 右栏主页面自然滚动；统一 Crash/ANR/卡顿/内存详情页顶部的面包屑与右上角返回按钮；`MemoryLeakIssueDetailView.vue` 在存在关联报告时默认折叠上方「代表引用链」；`MemoryLeakReportDetailView.vue` 根据路由来源参数准确区分「全部报告」与「泄漏问题」面包屑。
- **版本分析与 SDK 配置**：`VersionAnalysisView.vue` 增加指标极性语义着色与结构化问题变化栅格，版本表覆盖明细改为行内展开按钮；`SdkConfigView.vue` 主按钮改用 `--primary`、42 项布尔项改为 `role="switch"` 开关、增加脏数据吸底保存条与毫秒换算提示、Jank 卡片独立跨两列消除 FPS 卡片底部留白；`AppSettingsView.vue` 将顶部「进入崩溃概述」改为次级按钮「应用总览」，修复 `AnalysisAdminPanel.vue` 单行对齐。

## Risks / Trade-offs

- **[Risk] 现有 96 个 Vitest 组件测试中，部分断言可能依赖旧文案（如 `OWNER`、`clickhouse`、默认 `P50`、或 `IssueTrackingPanel` 默认展开的表单元素）** → **Mitigation**：逐模块实施后立即运行对应 `*.test.ts` 与全量 `npm test`，同步更新仅涉及展示文案/默认折叠态的测试断言，严格保持业务权限、乐观锁、URL 参数与取消请求测试不变。
- **[Risk] 统一全局 `<select>` / `input` 样式可能影响局部紧凑工具栏的高度对齐** → **Mitigation**：通过明确的作用域类名（如 `.control-compact` / `.filter-panel`）分级控制高度（常规 `38px`、紧凑筛选 `34px`），在 1280px 与 1440px 浏览器下逐页复查截图。
- **[Risk] 挂起率趋势图默认只展示单一主算法时，原有双算法测试期望可能默认断言同时看到两组算法序列** → **Mitigation**：在 `JankMetricsView` 测试中同步覆盖「默认单算法展示」与「点击全部对比展示双算法 62/64 点」两种场景，保留完整双算法能力与点数上限提示。
