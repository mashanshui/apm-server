# Design

## Context

参见 `proposal.md - Why`。本变更覆盖前端四个分析模块（Crash、ANR、卡顿、内存泄漏）的列表页、双栏问题详情页和单报告详情页，全部改动限定在 `frontend/` 展示与交互层，不涉及任何后端接口或数据模型变更。

现有实现中存在两类跨模块模式：
1. **悬停/聚焦展开缩略文本**：分布于全局样式 `.analysis-table .fingerprint:is(:hover, :focus-visible)`、[CopyableValue.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/CopyableValue.vue)、[EventTable.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/EventTable.vue)、[AnrEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/AnrEventDetailView.vue) 及 [JankCallTree.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/JankCallTree.vue)。
2. **原生 `<details>` 过度折叠**：分布于详情上下文卡片（`CrashEventDetailView`、`AnrEventDetailView`、`JankEventDetailView`）、共享处理面板（`IssueTrackingPanel`）、内存泄漏问题详情与报告正文（`MemoryLeakIssueDetailView`、`MemoryReportContent`）、诊断内存文本（`DiagnosticMemory`）以及内存表格单元格（`MemoryLeakIssueTable`、`MemoryLeakReportListView`）。

## Goals / Non-Goals

**Goals:**
- 全站消除因鼠标悬停或键盘聚焦导致的列表行高、侧栏条目或调用树行高跳动。
- 在详情页和报告页中直接呈现高频核心信息，消除冗余折叠层级（尤其是已按 Tab 分区后的二次折叠以及无数据时的空折叠）。
- 统一 Crash、ANR、卡顿三端列表的指纹缩略展示与同行对齐风格。
- 保持所有既有的数据安全、剪贴板失败降级、权限隔离、请求取消、URL 恢复与键盘可访问性不变。

**Non-Goals:**
- 不修改后端接口、返回字段、权限校验逻辑或路由结构。
- 不移除确有折叠价值的区域：详情页顶部低频筛选（「筛选上报 / 筛选报告」）、列表「高级筛选」、左栏上报记录收起按钮（`ReportListToggle`）、非空「变更历史」、Native 单帧「查看符号来源」、内存长引用链（>5 节点）中间省略折叠、火焰图可访问树、版本对比规则与依据、用户菜单及用户分析监控类型多选。
- 不改动 `JankIssueTable` 中基于绝对定位悬浮气泡（`role="tooltip"`）的精确消息 P50/P90/P99 提示框（不撑开行高）。
- 不再追求“1280×840 首屏必须露出堆栈起始内容”的约束，优先保证核心详情与问题处理区直接可读可操作。

## Decisions

### 1. 悬停缩略交互统一策略
- **决策**：全部删除 `:hover` / `:focus-visible` / `:focus-within` 下把单行截断改为 `white-space: normal` 或 `display: block` 的样式；保留单行 `overflow: hidden; text-overflow: ellipsis; white-space: nowrap;`，配合原生 `title` 与旁侧「复制」按钮查看或复制完整授权值。
- **CopyableValue 降级保留**：[CopyableValue.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/CopyableValue.vue) 中删除 `.copy-value:is(:hover,:focus-within) .full-value { display:block; }`，仅在 `result === 'failed'` 时渲染并显示 `.full-value.fallback`，同时在按钮上补充 `:title="available ? value! : undefined"`。
- **替代方案**：用自定义浮层 Popover 替代行内展开。未采用，因为用户明确要求空间不够时直接缩略展示即可，且旁边已有一键复制按钮与详情页完整字段，引入浮层只会增加复杂度和遮挡风险。

### 2. 指纹与同行操作元素对齐（IssueTable / AnrListView）
- **决策**：
  - [IssueTable.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/IssueTable.vue) 将指纹按钮、`CopyableValue` 与「正式 / 临时」徽章包裹在 `display: flex; align-items: center; gap: 6px; flex-wrap: nowrap; min-width: 0;` 容器中，仅让 `.fingerprint` 收缩并单行截断（`flex: 0 1 auto; min-width: 0; max-width: 17ch; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;`），按钮与徽章 `flex-shrink: 0`。
  - [AnrListView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/AnrListView.vue) 将原本跨行展开的 `<code>{{ row.group.fingerprint }}</code>` 改为同款单行缩略容器（`max-width: 17ch; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;` + `:title`）配同行「复制」按钮，与 Crash / 卡顿列表保持一致。

### 3. 详情与问题处理区去折叠 / 默认展开策略
- **常驻展示（移除 `<details>`）**：
  - [CrashEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/CrashEventDetailView.vue)：将「错误详情」从 `<details class="panel detail-card event-context">` 改为 `<section class="panel detail-card event-context">`，保留标题行（时间、版本、异常类型、符号化状态徽章）和完整字段网格。
  - [AnrEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/AnrEventDetailView.vue)：将「事件信息」从 `<details>` 改为 `<section>` 常驻卡片。
  - [JankEventDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/JankEventDetailView.vue)：将「运行环境与用户分析」从 `<details>` 改为常驻分区，置于摘要卡片下方或内部分隔区。
  - [IssueTrackingPanel.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/IssueTrackingPanel.vue)：将外层 `<details class="panel detail-card tracking">` 改为 `<section class="panel detail-card tracking">`，顶部展示标题、当前状态徽章、修复核验徽章、负责人、修复版本与权限/变更数提示，正文直接展示修复核验与编辑表单/只读字段；底部「变更历史」在 `current.history.length > 0` 时保留默认折叠 `<details class="history">`，在 `current.historyTotal === 0`（无记录）时仅渲染静态说明文字，不渲染空折叠按钮。
  - [MemoryLeakIssueDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/MemoryLeakIssueDetailView.vue)：标题下方的「完整类名」去掉 `<details>`，当 `issue?.leakClass?.includes('.')` 时直接以 `<p class="full-class-name"><code>{{ issue.leakClass }}</code></p>` 展示。
  - [MemoryReportContent.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/MemoryReportContent.vue)：「线程」Tab 内去掉外层 `<details aria-label="线程分组">`，改为 `<section class="panel report-panel report-section" aria-label="线程分组">` 直接展示线程前缀分组（每个前缀子分组 `group` 仍保持可展开查看完整线程列表）；「原文」Tab 内去掉外层 `<details aria-label="原始报告">`，改为 `<section class="panel report-panel report-section" aria-label="原始报告">`，仅在 `tab === 'raw'` 时计算 `JSON.stringify(props.report.report, null, 2)`，保持懒格式化性能优势。
  - [MemoryLeakIssueTable.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/MemoryLeakIssueTable.vue) 与 [MemoryLeakReportListView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/MemoryLeakReportListView.vue)：去掉单元格中的 `<details>` 类名/页面名折叠，直接展示短类名（`<strong :title="issue.leakClass">{{ issue.leakClass.split('.').pop() }}</strong>` / `<span :title="report.scene">{{ report.scene.split('.').pop() }}</span>`），保持表格整洁无小三角。
- **默认展开（保留可收起或按条件展开）**：
  - [MemoryLeakIssueDetailView.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/views/MemoryLeakIssueDetailView.vue)：「问题趋势」`<details open aria-label="问题趋势">`（并将 `showTrend` 初始值改为 `true`，挂载时即正常渲染图表，避免 0 宽画布问题）和「代表引用链」`<details open aria-label="完整引用链">`。低频的「筛选报告」保持默认折叠。
  - [DiagnosticMemory.vue](file:///Volumes/工作空间/IdeaProjects/apm-server/frontend/src/components/DiagnosticMemory.vue)：当 `memory[item.key]` 为非空字符串时，渲染默认展开的 `<details open>` 展示原文；当为 `null` / `undefined` / `''` 时，渲染静态提示行（如 `meminfo：未取得原文` / `内容为空`），不再渲染空折叠按钮。

## Risks / Trade-offs

- **[Risk] 内存泄漏问题详情中 `showTrend` 默认 `true` 时，图表容器是否在加载期出现宽度异常** → `MemoryLeakTrendChart` 仅在 `trendHasData && showTrend` 且 `details` 处于 `open` 状态时挂载，此时容器已具备真实宽度；仍保留 `@toggle` 同步 `showTrend`，收起后可释放图表实例。
- **[Risk] 既有 Vitest 测试断言了原 `<details>` 的默认闭合状态或 `attributes('open')`** → 排查并更新受影响的单元测试（如 `MemoryLeakReportDetailView.test.ts`、`MemoryLeakIssueDetailView.test.ts`、`CopyableValue.test.ts`、`IssueTrackingPanel.test.ts`、`DiagnosticMemory.test.ts` 等），补充针对“非空默认展开 / 无数据不渲染空折叠 / 剪贴板失败才显示 fallback”的测试覆盖。
- **[Risk] 去掉首屏露出堆栈的约束后，详情页纵向滚距略增** → 保持合理间距与清晰的卡片层级，确保右栏独立滚动平滑，各区块视觉边界清晰不拥挤。

## Migration Plan

纯前端视图与样式变更，无数据迁移或兼容窗口。变更完成后运行 `npm run typecheck`、`npm test`、`npm run build` 及本地/浏览器页面核验即可；回滚仅需还原对应前端提交。
