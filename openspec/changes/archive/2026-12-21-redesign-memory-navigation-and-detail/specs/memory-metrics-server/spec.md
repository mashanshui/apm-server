## ADDED Requirements

### Requirement: 按单项峰值查询最高的运行

系统 MUST 提供成员会话接口 `GET /api/v1/apps/{appId}/memory-metrics/runs`，仅接受 `metric`（pss、vss、java_heap，默认 pss）、from、to、appVersion、osVersion、deviceModel、processName、scene、foreground、timeoutMs。沿用概览的校验、默认 24 小时、最长 31 天和截止时间 UTC 左闭右开规则。选中指标须非空，scene 和 foreground 仅匹配该项。按应用和事件去重后，以峰值字节降序、最后采样时间降序、eventId 字符串升序取前 20 条。MUST 保持原概览和趋势的分位数、有效运行数与时间归属规则。

#### Scenario: 零值、部分缺失和延迟补报
- **WHEN** 同一进程一轮只有前台 A 的零值 PSS，在下一次启动补传两次，截止恰为 from，另一轮截止恰为 to
- **THEN** 筛选前台 A 的 PSS 仅返回第一轮一次，使用原身份和峰值时刻，查询 Java 堆时两轮均不命中

#### Scenario: 全局排序和并列
- **WHEN** 同一筛选有 25 轮等值记录，部分截止时间相同，其他应用另有更高峰值
- **THEN** 按规定次序稳定返回本应用前 20 条，概览仍统计 25 轮，内存验证模式与持久库结论一致

#### Scenario: 入参和权限
- **WHEN** 请求含 interval、limit、其他未知参数、非法指标、无效超时或超长窗口，或调用方没有应用访问权
- **THEN** 授权成员的参数错误返回 400，未登录或无权按既有成员接口拒绝，App Key 和只读 Agent 凭据不能单独访问

### Requirement: 运行响应与查询预算

运行查询 MUST 返回 appId、from、to、metric、dataSource、status 及 items。每项只含 eventId、appVersion、deviceModel、processName、anonymousDeviceId（设备摘要）、processId、lastSampledAt、peakAt、bytes、scene、foreground。缺失的可选信息返回 null。持久查询 MUST 在数据库完成过滤、去重、排序和截取，受时间、扫描、内存及响应预算约束，不读取全部运行到应用层或加载报告正文。

#### Scenario: 明确区分时刻
- **WHEN** 一轮 Java 堆峰值早于查询窗口，最后采样时间在窗口内
- **THEN** 响应为 ok，保留窗口外的 peakAt 和窗口内的 lastSampledAt，不用上报时间覆盖二者

#### Scenario: 无数据与失败
- **WHEN** 没有匹配记录，或数据库超时、资源超限、存储不可用
- **THEN** 仅成功空结果为 no_data 且 items 为空，失败分别返回 408、422、503，不返回部分成功

### Requirement: 跨来源精确匹配公共维度

系统 MUST 对峰值概览、趋势和运行查询使用同一版本、机型和进程名规范化规则，与报告侧按去除首尾 ASCII 空白后的完整字符串区分大小写匹配，不做数值转换、前缀匹配或模糊替代。新运行 MUST 在展示脱敏前生成应用与字段隔离的版本、机型匹配摘要。展示脱敏不变，不额外保存原文，接口与日志不得输出内部摘要。历史无摘要记录只能按可辨识的存量值匹配，禁止用脱敏占位符或其他来源猜测原值。

#### Scenario: 展示相同但原值不同
- **WHEN** 版本 202612191230 和 202612191231 的峰值显示值均被遮盖，使用第一个版本及含数字与空格的机型查询
- **THEN** 只命中第一个版本的对应运行，三端点与报告侧按相同条件精确匹配，旧的已遮盖记录不得归给任一个版本

#### Scenario: 新旧混合和重试
- **WHEN** 同一窗口包含无摘要的可辨识旧值、旧占位符和新记录，已接收的旧事件又重传
- **THEN** 精确查询仅计可辨识的匹配记录，无维度筛选时仍统计全部有效运行，重传不覆盖旧值或重复计数，验证模式与持久库一致

### Requirement: 三指标概览一次聚合

每次成功查询持久库峰值 summary MUST 只执行一次峰值聚合，并从同一结果返回三项各自的有效运行数、平均值和分位数。MUST 保留每项独立的有效性判断、零值、缺失和预算错误语义，不能因缺少一项而丢弃整轮。

#### Scenario: 各项命中范围不同
- **WHEN** 前台场景 A 命中两轮 PSS、一轮零值 Java 堆且无 VSS
- **THEN** 数据库只执行一次概览聚合，三项有效运行数分别为 2、1、0，Java 堆为真实零，VSS 统计为 null，原有分位数结果不变

#### Scenario: 单次聚合超限
- **WHEN** 本次聚合超时或超出预算
- **THEN** 整个概览明确返回相应错误，不按指标拆分重试或拼接部分结果
