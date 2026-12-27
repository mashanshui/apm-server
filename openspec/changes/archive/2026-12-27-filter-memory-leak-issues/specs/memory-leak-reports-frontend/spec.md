# Spec Delta

## MODIFIED Requirements

### Requirement: 聚合列表与行内引用链

页面 MUST 显示问题类名、SDK 原因、signature、引用链摘要、最近发生时间、次数及占比、影响设备及占比、版本集合和分页排序。引用链 MUST 可在行内展开，展示 gcRoot、referenceType、declaredClass（若存在）和 reference，保留原顺序，长内容可阅读。每个问题行 MUST 提供进入问题详情的入口，并携带当前时间范围与公共筛选。内容 MUST 按文本安全渲染；未知或缺失信息不替换为零。页面 MUST 标明为 SDK 报告的疑似问题且仅统计 `Activity Leak` 与 `Fragment Leak`（其他原始报告路径可在「全部报告」查看），不将原因统一重命名为单一类型，不显示无来源的最大泄漏内存。

用户确认：signature 恰为 `.`、`..` 或包含空字符时的详情导航暂不属于本次支持范围。

#### Scenario: 展开与收起
- **WHEN** 用户展开一个问题
- **THEN** 当前页显示该问题的完整引用链，无需进入详情页，收起后保留筛选和分页

#### Scenario: 进入问题详情
- **WHEN** 用户点击某问题的详情入口
- **THEN** 跳转到该 signature 的问题详情页，时间范围与公共筛选保持一致，返回列表时恢复原筛选和分页

#### Scenario: 无法支持的内存量
- **WHEN** 报告仅包含语义不明的 size
- **THEN** 页面不显示最大泄漏内存或 retained size，类名和引用字段中的 HTML 字符按普通文本显示

### Requirement: 报告详情页疑似问题与对象统计

报告详情页 MUST 完整列出该报告的全部引用链（原因、类名、节点数，不按泄漏问题类型隐藏大数组、大图等路径），可展开查看与问题详情页一致的引用链。仅当路径的 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 时，独立报告详情 MUST 提供跳转到对应问题详情的入口；对其他 `leakReason` 的路径，页面 MUST NOT 提供进入问题详情的链接，并标明该路径不计入泄漏问题统计。页面 MUST 分别展示 leakObjects（类名、objectId、size 原值、extDetail）和 classInfos（类名、实例数）。size MUST 标注为 SDK 原值且不换算为内存字节；页面 MUST NOT 按数组位置把 leakObjects 与引用链一一关联。

#### Scenario: Bitmap size 原值
- **WHEN** leakObjects 中 Bitmap 的 size 为 2073600、extDetail 为 1920 x 1080
- **THEN** 页面显示 size 原值与尺寸说明，不显示为约 1.98 MB

#### Scenario: 对象与引用链数量不一致
- **WHEN** leakObjects 与 gcPaths 数量或内容不对应
- **THEN** 两个区域独立展示，不生成对象与引用链的配对关系

#### Scenario: 区分可跳转与不可跳转的报告路径
- **WHEN** 独立报告详情同时包含 `Activity Leak`、`Fragment Leak` 以及 `Primitive Array Size Over Threshold` 路径
- **THEN** 所有路径均按原顺序展示且可展开查看完整引用链，仅 `Activity Leak` 与 `Fragment Leak` 路径显示「查看问题详情」入口，`Primitive Array Size Over Threshold` 路径不显示跳转入口并提示不计入泄漏问题统计

### Requirement: 从独立报告固定原始样本

从独立报告的某条 `Activity Leak` 或 `Fragment Leak` 路径进入对应问题 MUST 固定原 eventId，先按应用和事件授权读取并核实该报告包含对应 signature 且 `leakReason` 为 `Activity Leak` 或 `Fragment Leak` 的路径，使用包含原报告发生时刻的有效窗口，再加载同组第一页。固定样本无需位于当前页，MUST 标注来源，避免重复计数。普通选中事件仍执行当前页校验。固定状态刷新可恢复，返回独立报告保留原入口与筛选。

#### Scenario: 七天前且不在首页
- **WHEN** 从时间线打开七天前的报告，进入某 Activity Leak 或 Fragment Leak 签名，报告按发生时间排在第十页
- **THEN** 右栏立即定位原报告，同组列表仅查第一页，不遍历前九页或替换成最新报告，翻页保留固定样本，用户主动选择其他报告后解除固定

#### Scenario: 上下文冲突
- **WHEN** 原窗口未覆盖报告、切换到另一签名后旧关键词不适用，或固定事件不存在、越权、签名不匹配或对应路径不属于 `Activity Leak` / `Fragment Leak`
- **THEN** 对有效报告明确重建覆盖窗口并移除冲突条件，原入口可返回，对无效目标按权限和错误语义提示，不显示不匹配正文或静默改选
