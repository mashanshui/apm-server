# Tasks

## 1. 全站设计底座、可访问性与共享基础设施

- [x] 1.1 更新 `frontend/src/style.css` 语义对比度变量（`--muted`、`--warning`、placeholder）达到 WCAG 2.1 AA 基准，补充 `html { scroll-padding-top: 72px; }` 与全局统一 `input`/`textarea`/复选框外观样式，封装通用下拉选择组件 `AppSelect.vue`（方案 A 精密线性样式）替换全站原生 `<select>` 并统一同行控件高度对齐、行内操作链最小点击区与危险色规范，运行 `npm --prefix frontend run typecheck` 验证无样式或构建错误
- [x] 1.2 更新 `frontend/src/components/AppLayout.vue`，增加键盘可见的「跳到主内容」链接（`skip-link`）与 `#main-content` 目标，移除侧栏底部写死的静态「服务运行正常」绿点并替换为诚实的桌面控制台元信息，更新并运行 `npm --prefix frontend run test -- --run AppLayout` 验证通过
- [x] 1.3 在 `frontend/src/utils/format.ts` 集中补充中文映射与格式化工具（`formatAppRole`、`formatDataSource`、`formatMetricDimension`、`formatMetricStatus`、`formatTokenStatus`、`formatDurationHint` 及补零日期/统一千分位格式化），并在 `AppListView.vue`、`UsersView.vue`、`AppMembersView.vue`、`SymbolVersionDetailView.vue` 替换零散硬编码与非统一日期/操作样式，补充单元测试并运行 `npm --prefix frontend run test -- --run format AppListView UsersView AppMembersView SymbolVersionDetailView` 验证通过
- [x] 1.4 在 `frontend/src/utils/chartTheme.ts` 统一支持 `prefers-reduced-motion` 自动关闭 ECharts 动画、增大 `grid.top` 避免 Y 轴名称与图例碰撞，并为多序列折线图提供线型/节点形状辅助区分；新建通用 `frontend/src/components/TimeRangeBar.vue`（左对齐紧凑分段胶囊 + `aria-pressed` 激活态）并补充组件测试，运行 `npm --prefix frontend run test -- --run TimeRangeBar trendDisplay` 验证通过

## 2. Crash 与 ANR 详情首屏及概述布局重塑

- [x] 2.1 重构 `frontend/src/components/IssueTrackingPanel.vue` 为「默认紧凑单行摘要条 + 点击编辑处理行内展开表单」模式（保持 `REOCCURRED`/`NEEDS_VERIFICATION` 提示、命中样本直达与有写权限成员「确认重开」在摘要态直接可见，保留乐观锁 409 草稿与只读权限边界），同步更新并运行 `npm --prefix frontend run test -- --run IssueTrackingPanel` 验证通过
- [x] 2.2 更新 `frontend/src/views/CrashEventDetailView.vue`、`frontend/src/views/AnrEventDetailView.vue` 与 `frontend/src/components/StackTrace.vue`：移除 Crash 右栏内部嵌套滚动条以统一左栏吸顶 + 右栏主页面自然滚动，统一详情页顶部的面包屑与右上角返回按钮，为 JVM 还原堆栈增加行号、业务帧高亮与自动换行开关，将 Native 详情顶部 3 个同色告警横幅分级去噪并优化异常名换行，运行 `npm --prefix frontend run test -- --run CrashEventDetailView CrashEventDetailAuth StackTrace AnrEventDetailView` 验证通过
- [x] 2.3 更新 `frontend/src/views/CrashOverviewView.vue`、`frontend/src/views/CrashIssuesView.vue`、`frontend/src/views/AnrListView.vue` 与 `frontend/src/views/HealthOverviewView.vue`：接入统一 `TimeRangeBar` 快捷时间预设（含激活态），将崩溃概述的「趋势粒度」迁入趋势图头部并移除低密度右侧「统计状态」卡片以实现全宽趋势图，统一应用总览卡片语义色与表格千分位格式，运行 `npm --prefix frontend run test -- --run CrashNavigation AnrListView HealthOverviewView` 验证通过

## 3. 卡顿、FPS 与挂起率可读性治理

- [x] 3.1 更新 `frontend/src/components/JankMetricSummary.vue` 与 `frontend/src/components/JankMetricTrendChart.vue` / `frontend/src/views/JankMetricsView.vue`：分离挂起率 KPI 卡片数值与长单位消除 8 张卡片孤字断行；多算法并存时挂起率趋势图默认仅渲染单一主算法（优先 `frame-metrics-v1`，否则首个可用算法）并在趋势图头部提供算法切换器（支持切换单算法或展开全部算法对比，全部对比时以实线/虚线区分），更新并运行 `npm --prefix frontend run test -- --run JankMetricSummary JankMetricsView jankMetricChart` 验证通过
- [x] 3.2 更新 `frontend/src/components/JankMetricDimensionsTable.vue`、`frontend/src/views/JankIssuesView.vue`、`frontend/src/views/JankEventDetailView.vue`、`frontend/src/components/JankFlameGraph.vue` 与 `frontend/src/components/JankCallTree.vue`：多维表显示中文维度名与中文状态、统一小数位对齐并消除长 Activity 类名拦腰断词；卡顿概述/列表改用统一 `TimeRangeBar` 与标准表单控件；卡顿详情统一页头面包屑与右上角返回按钮；火焰图窄节点文本补 `…` 平滑省略，运行 `npm --prefix frontend run test -- --run JankIssuesView JankEventDetailView JankFlameGraph JankCallTree` 验证通过

## 4. 内存模块图表刻度、对齐与去重

- [x] 4.1 更新 `frontend/src/components/MemoryMetricTrendChart.vue`、`frontend/src/views/MemoryOverviewView.vue` 与 `frontend/src/views/MemoryMetricsView.vue`：趋势图先换算为 MiB 数值再交由 ECharts 生成规整整数刻度；对齐内存概述左右双图卡片头部与绘图区；运行峰值默认选中分位与汇总卡高亮统一为 `P95` 且支持点击汇总分位卡联动切换趋势；接入 `TimeRangeBar` 并清理高峰值运行副标题中裸露的英文 `clickhouse`，更新并运行 `npm --prefix frontend run test -- --run MemoryOverviewView MemoryMetricsView MemoryMetricSummary MemoryRunsPanel` 验证通过
- [x] 4.2 更新 `frontend/src/views/MemoryLeakIssueDetailView.vue`、`frontend/src/views/MemoryLeakReportDetailView.vue` 与 `frontend/src/views/MemoryLeakReportsView.vue`：问题详情存在同组关联报告时默认折叠上方「代表引用链」消除重复铺展；独立报告详情按实际来源准确展示「全部报告」或「泄漏问题」面包屑与返回入口；统一数据源徽章样式，运行 `npm --prefix frontend run test -- --run MemoryLeakIssueDetailView MemoryLeakReportDetailView MemoryLeakReportsView` 验证通过

## 5. 版本分析、SDK 配置、应用设置、用户分析与登录页升级

- [x] 5.1 更新 `frontend/src/views/VersionAnalysisView.vue`：指标对比表按极性为变化列增加语义着色与方向标识，「目标覆盖下降」改为标准警告横幅；「问题变化」改为结构化对齐布局并将回归分类升级为语义徽章；版本列表收拢常驻蓝色折叠子行并改为行内按需展开；替换零散硬编码色值为语义变量，运行 `npm --prefix frontend run test -- --run VersionAnalysisView` 验证通过
- [x] 5.2 更新 `frontend/src/views/SdkConfigView.vue`：主按钮「保存并发布」回归 `--primary` 蓝色并右对齐至页头，有未保存改动时展示吸底浮动保存栏；布尔项改为语义 `role="switch"` 开关；毫秒输入框旁展示人读时间换算提示；将 Jank 卡片跨两列均衡布局并清理页内硬编码色值，更新并运行 `npm --prefix frontend run test -- --run SdkConfigView` 验证通过
- [x] 5.3 更新 `frontend/src/views/AppSettingsView.vue`、`frontend/src/components/AnalysisAdminPanel.vue`、`frontend/src/components/QueryTokenPanel.vue`、`frontend/src/views/UserAnalysisView.vue` 与 `frontend/src/views/LoginView.vue`：应用设置收拢多主按钮（顶部改为次级「应用总览」按钮）、修复 Worker 创建表单单行对齐、查询 Token 状态中文化；用户分析补充副标题、为 9 类事件时间线增加语义色标、统一蓝色详情链接并优化方法名换行；登录页补充密码显隐切换、主标题行平衡及窄视口首屏表单可见性，运行 `npm --prefix frontend run test -- --run AppSettingsView AnalysisAdminPanel QueryTokenPanel UserAnalysisView LoginView` 验证通过

## 6. 全量自动化验证与桌面浏览器复检

- [x] 6.1 在 `frontend/` 执行完整 `npm run typecheck`、`npm test`、`npm run build`，确保所有测试文件与生产构建 100% 通过
- [x] 6.2 使用桌面浏览器在 `1280×840` 与 `1440×900` 视口逐页复核改造后的核心页面（登录、应用总览、版本分析、崩溃概述与 JVM/Native 详情、ANR 详情、卡顿详情、FPS 与挂起率、内存概述/峰值/泄漏详情、用户分析、应用设置、SDK 配置、符号表详情），确认零横向溢出、零控制台报错且所有 P0/P1/P2 视觉与交互问题均已闭环

## Workflow follow-up

- 待全部任务实现并复检通过后，执行 OpenSpec 归档并按生命周期自动触发 `$knowledge-sync` 同步前端及平台知识库文档。
