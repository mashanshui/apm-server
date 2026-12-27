# Tasks

## 1. 移除全站列表与侧栏悬停展开交互并统一缩略对齐

- [x] 1.1 清理全局样式与复用复制组件的悬停展开行为：删除 `frontend/src/style.css` 中 `.analysis-table .fingerprint:is(:hover, :focus-visible)` 折行撑开规则，删除 `frontend/src/components/CopyableValue.vue` 中 `:hover/:focus-within` 展示 `.full-value` 的样式并仅在剪贴板复制失败时渲染 `.full-value.fallback`（同时为按钮保留 `title` 提示），更新并运行 `CopyableValue.test.ts` 验证悬停不渲染 `.full-value` 且失败降级正常。
- [x] 1.2 统一 Crash / ANR / 卡顿列表缩略展示与对齐：在 `frontend/src/components/IssueTable.vue` 中将「指纹 + 复制 + 正式/临时徽章」改为同行 flex 对齐且仅指纹单行省略；在 `frontend/src/views/AnrListView.vue` 中将 64 位指纹改为单行省略 + 复制按钮 + `title` 提示；确认 `frontend/src/components/JankIssueTable.vue` 指纹保持单行省略且保留 P50/P90/P99 绝对定位 tooltip，并运行 `IssueTable.test.ts`、`AnrListView.test.ts`、`JankIssueTable.test.ts` 验证通过。
- [x] 1.3 移除详情侧栏与调用树的悬停撑开样式：删除 `frontend/src/components/EventTable.vue`、 `frontend/src/views/AnrEventDetailView.vue`（`.report:is(:hover, :focus-visible) code`）和 `frontend/src/components/JankCallTree.vue`（`.method:is(:hover, :focus-visible)`）中的悬停折行规则，保持单行省略与 `title` 提示，并运行 `EventTable.test.ts`、`AnrEventDetailView.test.ts`、`JankCallTree.test.ts` 验证通过。

## 2. 取消 Crash、ANR、卡顿详情页不必要折叠并消除空折叠

- [x] 2.1 调整共享「问题处理」面板（`frontend/src/components/IssueTrackingPanel.vue`）：将外层 `<details>` 改为常驻 `<section>` 直接展示状态、修复核验与表单/只读详情；「变更历史」在存在历史记录时保留默认折叠，在 0 条记录时渲染静态无变更说明而不渲染空折叠按钮；更新并运行 `IssueTrackingPanel.test.ts` 验证常驻展示与 0 条/非空变更历史表现。
- [x] 2.2 取消 Crash、ANR、卡顿详情上下文折叠：将 `frontend/src/views/CrashEventDetailView.vue` 的「错误详情」、`frontend/src/views/AnrEventDetailView.vue` 的「事件信息」和 `frontend/src/views/JankEventDetailView.vue` 的「运行环境与用户分析」从 `<details>` 改为常驻展示区域（保留顶部低频「筛选上报」折叠），并同步更新 `frontend/src/style.css` 中 `.event-context` 样式；运行 `CrashEventDetailView.test.ts`、`AnrEventDetailView.test.ts`、`JankEventDetailView.test.ts` 验证通过。
- [x] 2.3 优化「内存快照」Tab 原文区块（`frontend/src/components/DiagnosticMemory.vue`）：当 `meminfo` / `进程 status` / `进程 limits` 有原文内容时默认展开显示，当未采集或内容为空时改为静态说明文字而不渲染空折叠按钮；更新并运行 `DiagnosticMemory.test.ts` 验证有值默认展开与无值无折叠按钮。

## 3. 优化内存泄漏问题详情、报告详情与列表折叠展示

- [x] 3.1 优化内存泄漏问题详情（`frontend/src/views/MemoryLeakIssueDetailView.vue`）：标题下的「完整类名」取消 `<details>` 改为常驻次级文本展示；「问题趋势」与「代表引用链」默认展开（`open` 且 `showTrend` 初始为 `true`，确保图表正常渲染），保留「筛选报告」默认折叠；更新并运行 `MemoryLeakIssueDetailView.test.ts` 验证默认展开与趋势挂载正常。
- [x] 3.2 移除内存报告独立 Tab 内的重复外层折叠（`frontend/src/components/MemoryReportContent.vue`）：取消「线程」Tab 内的外层 `<details aria-label="线程分组">` 改为 `<section>` 直接展示线程前缀分组（保留单个前缀组的可展开交互）；取消「原文」Tab 内的外层 `<details aria-label="原始报告">` 改为 `<section>` 直接展示原始 JSON 与复制按钮，且仅在 `tab === 'raw'` 时执行 JSON 格式化；更新并运行 `MemoryLeakReportDetailView.test.ts` 与相关测试验证通过。
- [x] 3.3 清理内存列表表格单元格中的类名/页面名折叠三角：将 `frontend/src/components/MemoryLeakIssueTable.vue` 和 `frontend/src/views/MemoryLeakReportListView.vue` 单元格中的 `<details>` 改为直接展示短名配合 `title` 悬停完整名，更新并运行 `MemoryLeakIssueTable.test.ts` 与 `MemoryLeakReportListView.test.ts` 验证通过。

## 4. 全量校验与页面实测

- [x] 4.1 在 `frontend/` 执行 `npm run typecheck`、`npm test` 和 `npm run build`，验证全量 TypeScript 检查、所有 Vitest 单测和生产构建全部通过。
- [x] 4.2 在浏览器中核验 Crash 排行榜/问题列表/详情、ANR 列表/详情、卡顿列表/详情及内存泄漏列表/问题详情/报告详情，确认无鼠标悬停行高跳动、主要详情区均已直接展开、无空折叠按钮，并在 1280px+ 桌面视口下表格无横向滚动。
