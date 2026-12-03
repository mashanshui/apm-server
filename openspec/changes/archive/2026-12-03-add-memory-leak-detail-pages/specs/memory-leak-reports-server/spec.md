# Spec Delta

## ADDED Requirements

### Requirement: 查询应用下全部内存报告列表

系统 MUST 提供 GET /api/v1/apps/{appId}/memory-leaks/reports 并校验 Session 应用查看权限。接口 MUST 接受与 issues 相同的公共筛选参数（含可选 signature、keyword）及 page/pageSize（默认 1/20，最大 100），时间口径与 issues 一致，未知参数拒绝。当未提供 signature 且未提供 keyword 时，结果 MUST 包含无引用链（gcPaths 为空）的报告；当提供 signature 或 keyword 时，结果 MUST 仅包含存在匹配路径的报告，每报告只出现一次。结果 MUST 按 occurredAt 降序、eventId 升序稳定排序，返回匹配总数、dataSource 及与问题报告列表一致的标量列表项，MUST NOT 读取或返回报告正文或 HPROF 信息，并复用既有查询预算及 408/422/503 错误语义。

#### Scenario: 分页列出全部报告（含无引用链报告）
- **WHEN** 应用成员在未指定 signature 和 keyword 时请求应用报告列表，且范围内同时存在含引用链与无引用链的报告
- **THEN** 两类报告均按 occurredAt 降序、eventId 升序分页返回，且只含标量字段、不含 report 原文

#### Scenario: 按维度与关键词筛选报告
- **WHEN** 应用成员携带 dumpReason、deviceModel 或 signature/keyword 请求应用报告列表
- **THEN** 仅返回匹配条件的报告，同报告多条匹配路径只出现一次，且跨应用报告不可见

#### Scenario: 无匹配与非法参数
- **WHEN** 筛选范围内无报告，或请求含未知参数、超长时间范围、非法 page/pageSize
- **THEN** 前者返回空 items 与 total=0，后者返回 400

### Requirement: 查询问题下的报告列表

系统 MUST 提供 GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports 并校验 Session 应用查看权限。接口 MUST 接受与 issues 相同的公共筛选参数（signature 由路径给出，查询参数中不得重复）及 page/pageSize（默认1/20，最大100），时间口径与 issues 一致。结果 MUST 仅包含引用链中含该 signature 的报告，每报告只出现一次，按 occurredAt 降序、eventId 升序稳定排序，并返回匹配总数与 dataSource。

用户确认：signature 恰为 `.`、`..` 或包含空字符时的详情路径访问暂不属于本次支持范围；这不改变原有报告上报和保存规则。其他特殊字符 MUST 作为签名字面值处理，且不能绕过其他路径的安全校验。

#### Scenario: 分页列出匹配报告
- **WHEN** 应用成员请求某 signature 的报告列表，且匹配报告数超过 pageSize
- **THEN** 返回当前页报告及全部匹配总数，各页顺序稳定且同一报告不重复出现

#### Scenario: 同报告重复 signature
- **WHEN** 一份报告的 gcPaths 中含两条相同 signature 的路径
- **THEN** 该报告在列表中只出现一次

#### Scenario: 无匹配与非法参数
- **WHEN** signature 在筛选范围内无报告，或请求含未知参数、重复 signature、超长时间范围
- **THEN** 前者返回空 items 与 total=0，后者返回 400

### Requirement: 报告列表项字段与查询性能

报告列表每项 MUST 包含 eventId、occurredAt、appVersion、versionCode、deviceModel、manufacturer、sdkInt、scene、dumpReason、processName 和 anonymousDeviceId，缺失值返回 null 而非伪造默认值。持久化查询 MUST 在数据库侧完成筛选、去重、排序和分页，MUST NOT 为列表读取或返回报告正文，并复用既有查询预算及 408/422/503 错误语义。

#### Scenario: 列表不返回正文
- **WHEN** 匹配报告数远大于 pageSize
- **THEN** 响应只含当前页标量字段，不含 report 原文或 HPROF 信息

### Requirement: 查询单份报告详情

系统 MUST 提供 GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId} 并校验 Session 应用查看权限，按 appId 与 eventId 精确定位报告。响应 MUST 包含报告元数据（与列表项字段一致，另含 receivedAt、packageName、sessionId、processId、buildId、environment、channel）、已解析的引用链数组（signature、gcRoot、leakReason、instanceCount、path）及接收时保存的 report 原文。历史记录缺少 processId 时 MUST 返回 null，不得用 sessionId 推断。系统 MUST NOT 返回 HPROF 存储路径、附件摘要或下载入口，MUST NOT 将 size 换算为内存字节。

#### Scenario: 读取存在的报告
- **WHEN** 应用成员请求本应用内已保存的 eventId
- **THEN** 返回元数据、按原顺序的引用链和完整 report 原文，原文中的未知字段保留

#### Scenario: 无引用链的报告
- **WHEN** 请求的报告 gcPaths 为空
- **THEN** 正常返回详情，引用链数组为空

#### Scenario: 历史报告没有进程 ID
- **WHEN** 请求的历史报告保存了启动 ID，但未保存进程 ID
- **THEN** 原样返回启动 ID 且 processId 为 null，不使用启动 ID 补值

#### Scenario: 不存在或跨应用
- **WHEN** eventId 不是 UUID、不存在，或属于其他应用
- **THEN** 非法格式返回 400；不存在与跨应用均返回 404 EVENT_NOT_FOUND，不泄露其他应用报告是否存在
