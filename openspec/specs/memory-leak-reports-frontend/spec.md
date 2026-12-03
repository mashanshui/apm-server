# memory-leak-reports-frontend Specification

## Purpose

为授权应用成员提供基于 SDK 分析报告的 Java 内存泄漏问题页面，通过筛选、发生趋势、设备影响和可展开引用链帮助定位重复疑似问题，清楚区分没有数据与请求失败，并避免展示报告无法支持的内存量结论。

## Requirements

### Requirement: 提供应用内泄漏问题入口

前端 MUST 在「内存分析」导航分组下提供「内存指标分析」、「内存泄漏问题」（/apps/:appId/memory-leaks）与「内存报告列表」（/apps/:appId/memory-leaks/reports）入口，使用现有 Session 和应用上下文。内存泄漏问题页 MUST 包含筛选、趋势、问题表三个区域，仅消费授权后端 API。前端 MUST 提供问题详情路由 /apps/:appId/memory-leaks/issues/:signature 和报告详情路由 /apps/:appId/memory-leaks/reports/:eventId，与报告列表路由使用相同 Session 与应用上下文。前端 MUST 不提供 HPROF 解析或下载、工单、标签、备注或条件对比功能。

#### Scenario: 导航与权限
- **WHEN** 已登录应用成员打开内存泄漏问题或内存报告列表入口
- **THEN** 显示当前应用对应页面并保持「内存分析」分组展开及当前入口高亮；未登录执行现有登录跳转，无应用权限显示访问失败

#### Scenario: 详情路由权限
- **WHEN** 用户直接打开问题详情或报告详情深链接
- **THEN** 已登录成员看到详情；未登录执行登录跳转，无权限或报告不存在显示明确的失败状态

### Requirement: 筛选可恢复且状态隔离

页面 MUST 支持服务端定义的时间、版本、设备、进程名、场景、厂商、sdkInt、触发原因、设备 ID、signature 和关键词筛选，基础筛选外的字段可折叠。筛选、分页、排序和趋势粒度 MUST 保存到 URL，修改筛选重置第一页；切换应用不得展示旧应用请求结果。列表与趋势 MUST 独立显示加载、错误、重试和空数据状态。

#### Scenario: 深链接与请求竞态
- **WHEN** 用户刷新带筛选 URL，随后快速切换应用
- **THEN** 恢复合法查询条件，旧请求不能覆盖新应用数据

#### Scenario: 单区域失败
- **WHEN** 列表成功而趋势失败
- **THEN** 保留列表并在趋势区域提供错误和重试，不显示虚假的零值趋势

### Requirement: 展示发生与设备趋势

页面 MUST 提供发生次数/影响设备数切换及5分钟、小时、天粒度，显示服务端零值空桶。页面 MUST 不对每桶设备数求和冒充全区间设备数，不展示泄漏内存P50、影响用户、复现率或累计趋势。

#### Scenario: 同设备跨桶
- **WHEN** 同一设备在两个时间桶报告同一问题
- **THEN** 两桶各显示一个设备，全区间总设备数仍以服务端去重结果为准

### Requirement: 聚合列表与行内引用链

页面 MUST 显示问题类名、SDK 原因、signature、引用链摘要、最近发生时间、次数及占比、影响设备及占比、版本集合和分页排序。引用链 MUST 可在行内展开，展示 gcRoot、referenceType、declaredClass（若存在）和 reference，保留原顺序，长内容可阅读。每个问题行 MUST 提供进入问题详情的入口，并携带当前时间范围与公共筛选。内容 MUST 按文本安全渲染；未知或缺失信息不替换为零。页面 MUST 标明为 SDK 报告的疑似问题，不将大数组阈值等原因统一重命名为已确认 Activity 泄漏；不显示无来源的最大泄漏内存。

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

### Requirement: 内存报告列表页

前端 MUST 提供应用级内存报告列表页（/apps/:appId/memory-leaks/reports），复用公共筛选栏（支持时间范围及版本、设备、进程名、场景、厂商、sdkInt、触发原因、设备 ID、signature、keyword），并将筛选条件与分页保存在 URL 中；修改筛选 MUST 重置回第 1 页。页面 MUST 分页列出匹配报告的发生时间、版本、机型、厂商、SDK 版本、页面、触发原因、进程名和设备 ID，缺失值显示占位符，并独立显示加载、错误、重试与空状态。点击报告 MUST 进入报告详情页，返回时 MUST 回到内存报告列表并恢复原筛选和分页。

#### Scenario: 浏览全部报告并进入详情
- **WHEN** 已登录应用成员打开「内存报告列表」，且范围内存在含引用链与无引用链的报告
- **THEN** 页面分页展示全部报告标量信息；点击任意报告进入报告详情页，点击返回回到列表并保留原筛选与页码

#### Scenario: 筛选与分页同步到 URL
- **WHEN** 用户修改触发原因或时间范围并提交筛选
- **THEN** URL 更新为新筛选且页码重置为 1，刷新页面后恢复相同筛选与分页

#### Scenario: 空数据与请求失败
- **WHEN** 当前筛选范围没有报告，或后端请求失败
- **THEN** 分别显示明确的空状态或错误与重试按钮，不伪造零值报告

### Requirement: 问题详情页摘要与趋势

问题详情页 MUST 显示类名、SDK 原因、signature（可复制）、GC Root，以及该 signature 在当前筛选范围内的发生次数、影响设备数、最近发生时间和版本集合，并显示按该 signature 过滤的发生/设备趋势。页面 MUST NOT 使用按单个 signature 过滤后的占比冒充全应用占比。时间范围与筛选 MUST 保存在 URL 中，摘要、趋势和报告列表 MUST 独立显示加载、错误、重试与空状态。

#### Scenario: 不显示失真占比
- **WHEN** 详情页以 signature 过滤查询摘要
- **THEN** 页面显示次数与设备数，不显示恒为 100% 的占比

#### Scenario: 筛选范围内无数据
- **WHEN** 用户调整时间范围后该问题没有发生
- **THEN** 摘要与趋势显示空状态，不显示虚假零值摘要

### Requirement: 问题详情页引用链展示

问题详情页 MUST 以纵向节点列表展示完整引用链，保留原顺序，标出起点与泄漏对象终点，以不同样式区分 referenceType，并支持复制单个节点。节点超过 5 个时 MUST 默认折叠中间节点并可展开；当前应用包名下的类名 MUST 突出显示。

#### Scenario: 长引用链折叠
- **WHEN** 引用链有 11 个节点
- **THEN** 默认显示首尾各 2 个节点及折叠提示，展开后按原顺序显示全部 11 个节点

### Requirement: 问题详情页报告列表

问题详情页 MUST 分页展示该问题下的报告，列出发生时间、版本、机型、厂商、SDK 版本、页面、触发原因和进程名，缺失值显示占位符。点击报告 MUST 进入报告详情页。

#### Scenario: 进入报告详情
- **WHEN** 用户点击报告列表中的一行
- **THEN** 打开该 eventId 的报告详情页，可返回问题详情并保留分页

### Requirement: 报告详情页元数据与运行时快照

报告详情页 MUST 显示事件元数据（包名、版本、versionCode、进程名、设备 ID、启动 ID、进程 ID、环境、渠道、buildId、机型、厂商、SDK 版本、发生与接收时间）及 runningInfo 运行时快照（触发原因、页面、JVM 已用/上限、PSS、RSS、VSS、线程数、FD 数、设备可用/总内存、启动时长、分析耗时）。三个 ID MUST 独立显示并支持复制，进程名不作为进程 ID。异常时间 MUST 使用 occurredAt 而非 nowTime。数值字段无法解析时 MUST 原样显示原文，缺失时显示占位符；与触发原因对应的指标 MUST 突出显示。

#### Scenario: 线程超限触发
- **WHEN** 报告 dumpReason 为 reason_thread_oom
- **THEN** 线程数指标被突出显示，线程分组区域默认展开

#### Scenario: 非数字字段
- **WHEN** pss 为带单位后缀的字符串或无法解析的值
- **THEN** 能解析时按 MB 显示，否则原样显示原文，不显示 0

### Requirement: 报告详情页疑似问题与对象统计

报告详情页 MUST 列出该报告的全部引用链（原因、类名、节点数），可展开查看与问题详情页一致的引用链，并可跳转到对应问题详情。页面 MUST 分别展示 leakObjects（类名、objectId、size 原值、extDetail）和 classInfos（类名、实例数）。size MUST 标注为 SDK 原值且不换算为内存字节；页面 MUST NOT 按数组位置把 leakObjects 与引用链一一关联。

#### Scenario: Bitmap size 原值
- **WHEN** leakObjects 中 Bitmap 的 size 为 2073600、extDetail 为 1920 x 1080
- **THEN** 页面显示 size 原值与尺寸说明，不显示为约 1.98 MB

#### Scenario: 对象与引用链数量不一致
- **WHEN** leakObjects 与 gcPaths 数量或内容不对应
- **THEN** 两个区域独立展示，不生成对象与引用链的配对关系

### Requirement: 报告详情页线程与原始报告

报告详情页 MUST 将 runningInfo.threadList 拆分为线程名，按去除末尾编号后的名称前缀分组并按数量降序显示，可展开完整线程名列表。页面 MUST 提供默认折叠的原始报告 JSON 区域，支持复制，所有内容按普通文本安全渲染。

#### Scenario: 大量同前缀线程
- **WHEN** threadList 含 Thread-2 至 Thread-701 等 700 个同前缀线程
- **THEN** 页面显示“Thread-* ×700”一类的分组，并可展开查看全部线程名

#### Scenario: 缺少线程列表
- **WHEN** runningInfo 不含 threadList 或其格式无法识别
- **THEN** 线程区域显示无数据，页面其他区域正常展示
