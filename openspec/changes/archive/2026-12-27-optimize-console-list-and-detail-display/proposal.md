# Proposal

## Why

当前 Web 控制台在多处列表和详情中存在两类影响浏览与排查效率的交互问题：一是鼠标悬停或键盘聚焦到缩略指纹、设备 ID、方法名或上报条目时，元素会自动切换为多行展开，导致整行高度剧烈跳动并挤乱同行操作按钮；二是问题详情页中「问题处理」「错误详情 / 事件信息 / 运行环境」「完整类名」「代表引用链」「问题趋势」以及已独立分 Tab 的内存线程/原文等核心功能区默认折叠，甚至在无数据时仍渲染可点击的空折叠按钮，增加了重复点击成本。本次统一清理全项目悬停撑开交互，并去掉不必要的折叠层级、直接展示核心详情内容。

## What Changes

- 移除全项目所有悬停/聚焦自动放大或折行撑开缩略信息的交互（覆盖 Crash 排行与问题列表、卡顿问题列表、内存泄漏问题列表与全部报告中的可复制字段、Crash/ANR 详情左侧上报栏及卡顿调用树方法名），统一保持单行省略号缩略、原生 `title` 提示与一键复制（剪贴板失败时仍保留降级纯文本展示）。
- 修复 Crash 问题列表「缩略指纹 + 复制 + 正式/临时徽章」同行对齐布局，并将 ANR 问题列表中的 64 位指纹统一为单行缩略 + 复制按钮展示。
- 取消详情页与列表中不必要的折叠按钮，改为直接常驻展示：Crash「错误详情」、ANR「事件信息」、卡顿「运行环境与用户分析」、Crash/ANR 共用「问题处理」外层卡片、内存泄漏问题详情「完整类名」、内存报告详情「线程」Tab 与「原文」Tab 的外层折叠，以及内存泄漏问题列表与全部报告单元格中的类名/页面名折叠三角。
- 将内存泄漏问题详情的「问题趋势」「代表引用链」以及 Crash/ANR「内存快照」Tab 中有内容的 `meminfo` / `进程 status` / `进程 limits` 调整为默认展开；「变更历史」为 0 条或内存快照原文未采集时直接显示静态无数据说明，不再渲染空折叠按钮。
- 保留确有折叠价值的低频或长内容区域（如详情页「筛选上报 / 筛选报告」、列表「高级筛选」、左栏上报记录收起按钮、非空「变更历史」、Native 单帧符号来源、内存长引用链 >5 节点中间折叠、火焰图可访问树及版本对比依据与规则）。
- 移除「详情首屏必须露出核心证据起始内容」的桌面规格约束，不再为迁就首屏高度而折叠核心处理与上下文信息。

## Capabilities

### New Capabilities

（无新增能力，全部为既有前端控制台与专题监控能力的交互规范修订。）

### Modified Capabilities

- `desktop-web-console`: 明确紧凑列表、侧栏与调用树长值保持稳定单行缩略且不因悬停或聚焦撑开行高；移除详情页“首屏必须能看到核心证据起始内容”的约束，改为直接展开核心详情、运行环境与问题处理面板，仅对低频筛选与长文本按需折叠。
- `jank-monitoring-frontend`: 卡顿详情中的「运行环境与用户分析」由可展开折叠改为常驻展示，调用树方法名悬停不再折行撑开。
- `memory-leak-reports-frontend`: 内存报告详情切入「线程」与「原文」独立标签页后直接展示线程分组与原始报告 JSON，不再在标签页内重复嵌套默认折叠层；问题详情与列表取消不必要的类名折叠并默认展开核心趋势与代表引用链。

## Impact

- 仅涉及 `frontend/` 视图、组件、全局样式与前端 Vitest 单元测试，不改变任何后端 HTTP API、数据库模型、MCP 工具或 Android SDK 行为。
- 预计修改文件集中在 `frontend/src/style.css`、`frontend/src/components/`（`CopyableValue.vue`、`IssueTable.vue`、`EventTable.vue`、`JankCallTree.vue`、`IssueTrackingPanel.vue`、`DiagnosticMemory.vue`、`MemoryReportContent.vue`、`MemoryLeakIssueTable.vue`）及 `frontend/src/views/`（`CrashEventDetailView.vue`、`AnrEventDetailView.vue`、`AnrListView.vue`、`JankEventDetailView.vue`、`MemoryLeakIssueDetailView.vue`、`MemoryLeakReportListView.vue`）和对应 `*.test.ts`。
