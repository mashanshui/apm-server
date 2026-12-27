# Spec Delta

## MODIFIED Requirements

### Requirement: 聚合问题且保持统计口径

系统 MUST 按应用内 signature 聚合问题，且仅将 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 的路径纳入泄漏问题与趋势统计；每报告每 signature 只贡献一次发生，instanceCount 不作为权重。同报告重复 signature 内容相同则合并、内容不同则拒绝。无路径报告或仅含非 `Activity Leak` / `Fragment Leak` 路径的报告 MUST 保存但不计入泄漏问题/趋势。每问题设备数为匿名设备去重数，发生占比分母为全部匹配问题发生次数，设备占比分母为全部匹配问题的设备去重数，不能使用当前分页作为分母。返回筛选范围内最新报告的路径/原因和去重版本集合。异常报告 MUST 不进入常规 memory_sample 统计。

#### Scenario: 多问题与重复路径
- **WHEN** 设备 D1 的报告 E1 含两条相同 Activity Leak 路径 A 和一条 Fragment Leak 路径 B，D1 的 E2 含 A，设备 D2 的 E3 含 A
- **THEN** A 次数为 3、设备数为 2、发生占比为 3/4，B 次数为 1、设备数为 1、发生占比为 1/4；总设备数为 2，设备占比分别为 1 和 1/2

#### Scenario: 没有引用链
- **WHEN** 合法异常报告的 gcPaths 为空
- **THEN** 接受并返回 issueCount=0，不增加泄漏问题或发生次数

#### Scenario: 过滤非 Activity/Fragment 路径
- **WHEN** 报告同时包含 `Activity Leak`、`Fragment Leak` 以及 `Primitive Array Size Over Threshold`、`Object Array Size Over Threshold`、`Bitmap Size Over Threshold` 等其他 `leakReason` 路径，或报告仅包含非 `Activity Leak` / `Fragment Leak` 路径
- **THEN** 系统完整保存报告事实与原始路径，但问题列表、问题占比分母与趋势统计仅计入 `Activity Leak` 和 `Fragment Leak` 路径，不含这两类路径的报告不增加问题总数、发生次数或影响设备数

### Requirement: 查询应用下全部内存报告列表

系统 MUST 提供 GET /api/v1/apps/{appId}/memory-leaks/reports 并校验 Session 应用查看权限。接口 MUST 接受与 issues 相同的公共筛选参数（含可选 signature、keyword）及 page/pageSize（默认 1/20，最大 100），时间口径与 issues 一致，未知参数拒绝。接口 MUST NOT 按 `Activity Leak`/`Fragment Leak` 过滤报告或路径：未提供 signature 且未提供 keyword 时包含无引用链及全量报告；提供时在全部路径上匹配，每报告只出现一次。结果 MUST 按 occurredAt 降序、eventId 升序稳定排序，返回匹配总数、dataSource 及与问题报告列表一致的标量列表项，MUST NOT 读取或返回报告正文或 HPROF 信息，并复用既有查询预算及 408/422/503 错误语义。

#### Scenario: 分页列出全部报告（含无引用链报告）
- **WHEN** 应用成员在未指定 signature 和 keyword 时请求应用报告列表，且范围内同时存在含引用链与无引用链的报告
- **THEN** 两类报告均按 occurredAt 降序、eventId 升序分页返回，且只含标量字段、不含 report 原文

#### Scenario: 按维度与关键词筛选报告
- **WHEN** 应用成员携带 dumpReason、deviceModel 或 signature/keyword 请求应用报告列表
- **THEN** 仅返回匹配条件的报告，同报告多条匹配路径只出现一次，且跨应用报告不可见

#### Scenario: 按非泄漏问题路径筛选全部报告
- **WHEN** 应用成员在全部报告列表中携带 `Primitive Array Size Over Threshold` 或 `Bitmap Size Over Threshold` 对应的 `keyword` 或 `signature` 进行筛选
- **THEN** 系统返回包含对应匹配路径的报告，不受泄漏问题仅限 `Activity Leak` / `Fragment Leak` 的口径限制

#### Scenario: 无匹配与非法参数
- **WHEN** 筛选范围内无报告，或请求含未知参数、超长时间范围、非法 page/pageSize
- **THEN** 前者返回空 items 与 total=0，后者返回 400

### Requirement: 查询问题下的报告列表

系统 MUST 提供 GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports 并校验 Session 应用查看权限。接口 MUST 接受与 issues 相同的公共筛选参数（signature 由路径给出，查询参数中不得重复）及 page/pageSize（默认1/20，最大100），时间口径与 issues 一致。结果 MUST 仅包含存在 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 且签名匹配该 signature 的路径的报告，每报告只出现一次，按 occurredAt 降序、eventId 升序稳定排序，并返回匹配总数与 dataSource。

用户确认：signature 恰为 `.`、`..` 或包含空字符时的详情路径访问暂不属于本次支持范围；这不改变原有报告上报和保存规则。其他特殊字符 MUST 作为签名字面值处理，且不能绕过其他路径的安全校验。

#### Scenario: 分页列出匹配报告
- **WHEN** 应用成员请求某 Activity Leak 或 Fragment Leak signature 的报告列表，且匹配报告数超过 pageSize
- **THEN** 返回当前页报告及全部匹配总数，各页顺序稳定且同一报告不重复出现

#### Scenario: 同报告重复 signature
- **WHEN** 一份报告的 gcPaths 中含两条相同 signature 的有效泄漏路径
- **THEN** 该报告在列表中只出现一次

#### Scenario: 非 Activity/Fragment 签名不返回同组报告
- **WHEN** 应用成员请求一条仅对应 `Primitive Array Size Over Threshold` 或 `Bitmap Size Over Threshold` 的 signature 的问题报告列表
- **THEN** 系统返回空 items 与 total=0，不将其作为泄漏问题的同组报告返回

#### Scenario: 无匹配与非法参数
- **WHEN** signature 在筛选范围内无报告，或请求含未知参数、重复 signature、超长时间范围
- **THEN** 前者返回空 items 与 total=0，后者返回 400
