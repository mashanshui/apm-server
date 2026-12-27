# Spec Delta

## MODIFIED Requirements

### Requirement: 问题详情页摘要与趋势

问题详情页 MUST 直接显示类名（含完整类名，无需折叠展开）、SDK 原因、signature（可复制）、GC Root，以及该 signature 在当前筛选范围内的发生次数、影响设备数、最近发生时间和版本集合，并默认展开按该 signature 过滤的发生/设备趋势与代表引用链。页面 MUST NOT 使用按单个 signature 过滤后的占比冒充全应用占比。时间范围与筛选 MUST 保存在 URL 中，摘要、趋势和报告列表 MUST 独立显示加载、错误、重试与空状态。

#### Scenario: 不显示失真占比
- **WHEN** 详情页以 signature 过滤查询摘要
- **THEN** 页面显示次数与设备数，不显示恒为 100% 的占比，并默认展开问题趋势与代表引用链

#### Scenario: 筛选范围内无数据
- **WHEN** 用户调整时间范围后该问题没有发生
- **THEN** 摘要与趋势显示空状态，不显示虚假零值摘要

### Requirement: 报告详情页线程与原始报告

报告详情页 MUST 将 runningInfo.threadList 拆分为线程名，按去除末尾编号后的名称前缀分组并按数量降序显示，切入「线程」标签页后直接展示分组列表（不再套外层折叠）并支持展开各前缀分组的完整线程名列表。页面 MUST 在「原文」标签页内直接展示原始报告 JSON（切入该标签页时再格式化），不再嵌套默认折叠层，支持复制，所有内容按普通文本安全渲染。

#### Scenario: 大量同前缀线程
- **WHEN** threadList 含 Thread-2 至 Thread-701 等 700 个同前缀线程且用户切入「线程」标签页
- **THEN** 页面直接显示“Thread-* ×700”一类的分组列表，无需先展开外层线程分组区域，并可展开单组查看全部线程名

#### Scenario: 缺少线程列表
- **WHEN** runningInfo 不含 threadList 或其格式无法识别
- **THEN** 线程区域直接显示无数据，页面其他区域正常展示

#### Scenario: 查看原始报告 JSON
- **WHEN** 用户切入「原文」标签页
- **THEN** 页面直接渲染原始报告 JSON 与复制按钮，无需再次点击展开外层折叠区域
