# memory-metrics-server Specification

## Purpose

为 Android 客户端提供统一的 PSS、VSS 与 Java 堆采样上传契约，使平台能够可靠去重并保存进程级内存测量，为授权用户提供统计口径一致、可解释且可验证的内存概览和时间趋势。

## Requirements

### Requirement: 接收运行期内存峰值汇总

系统 MUST 通过 `POST /ingest/v1/batches` 接收 `schemaVersion=2`、`eventType=memory_peak_summary` 和唯一对应的 `memoryPeakSummary` 载荷，沿用公共事件字段、JSON/gzip、应用 Key 和整批包名校验。系统 MUST 停止接收 `memory_sample`，不得将普通样本或 `memorySample` 兼容转换为运行峰值。内存泄漏报告不进入本统计。

#### Scenario: 拒绝错误应用凭据或包名
- **WHEN** 应用 Key 无效或批内包名不匹配该 Key
- **THEN** 系统沿用既有鉴权和整批包名拒绝语义，不写入任何该批内存事件

#### Scenario: 旧样本不能进入峰值链路
- **WHEN** 收到 memory_sample 或以 memorySample 充当峰值载荷
- **THEN** 系统永久拒绝，不混入运行峰值统计

### Requirement: 运行峰值载荷与采集区间校验

载荷 MUST 包含 processName（1..256 字符）、非负 Unix 毫秒 collectionStartedAt/lastSampledAt，满足 collectionStartedAt<=lastSampledAt，信封 occurredAt MUST 等于 lastSampledAt。pss/vss/javaHeap 三项峰值对象 MUST 至少一项非 null；每项提供时 MUST 包含 bytes（0..9007199254740991 的整数）、occurredAt（位于采集闭区间的 Unix 毫秒）、foreground（布尔值），可含 scene（非空时1..128字符的 Activity 名称）。每项可独立缺失，合法零值不得视为缺失，未知字段及不匹配的专属载荷 MUST 拒绝。PSS、虚拟地址空间、totalMemory-freeMemory 的字节口径 MUST 保持，不能接受客户端分位数或跨进程求和。

结构/类型错误沿用批次400，合法结构的业务校验错误沿用事件级永久拒绝，不影响同批其他合法事件。

#### Scenario: 部分指标采集成功
- **WHEN** 合法事件只提供 PSS 峰值，其时间和上下文合法
- **THEN** 系统接受原值，其他指标缺失，不补零或借用 PSS 上下文

#### Scenario: 三项峰值来自不同时刻
- **WHEN** 同轮 PSS、VSS、Java 堆分别在不同场景与前后台发生峰值
- **THEN** 系统分别保留三项时间与上下文，不要求它们相等

#### Scenario: 拒绝无效载荷
- **WHEN** 三项均缺失、值负数/浮点/超限、峰值对象残缺、起止倒置、峰值越界、occurredAt不等于lastSampledAt或同时带其他载荷
- **THEN** 系统依照既有结构与业务校验边界永久拒绝，不保存非法峰值

### Requirement: 运行峰值补报时间窗口

峰值历史窗口 MUST 独立可配置，默认90天，按 lastSampledAt 判断，恰好90天及更早返回不可重试 `EVENT_TIME_TOO_OLD`；未来容差沿用公共配置，超出返回 `EVENT_TIME_IN_FUTURE`。运行起点或单项峰值早于历史窗口但位于合法采集区间时 MUST 不因此拒绝。其他事件历史窗口 MUST 保持不变。

#### Scenario: 延迟启动补报与窗口边界
- **WHEN** 截止时间距接收8天的峰值事件补报，另有恰好90天的峰值事件与超过原窗口的普通领域事件
- **THEN** 前者接受，90天峰值返回永久过期，其他事件不会因峰值窗口而被放宽

#### Scenario: 长运行和未来偏差
- **WHEN** 运行起点早于90天而截止在窗口内，或截止超过允许未来容差
- **THEN** 前者按有序采集区间接受，后者返回永久未来时间错误

### Requirement: 重试不改变统计数量

系统 MUST 按 appId/eventId 去重；客户端封存、跨启动补传及重试 MUST 使用原 ID、载荷、时间、版本和身份，不得使用上传进程信息改写。相同事件的批内重复、并发、服务重启及跨接收日期重试 MUST 在查询中只贡献一次运行，重复请求不得覆盖已接受的峰值。系统 MUST 在持久化成功后才返回 accepted，重复返回 duplicate，存储暂时失败返回可重试错误，不得返回虚假的 accepted/no_data。系统 MUST 提供持久化与本地内存验证模式，并标明数据来源。持久峰值默认以 lastSampledAt 保留90天；历史普通样本 MUST 不参与新统计，也不得自动推断为运行峰值。

#### Scenario: 并发与跨日重复上传
- **WHEN** 同一封存事件并发上传，或跨服务重启、跨接收日期再次上传
- **THEN** 首次可靠写入接受，重试得到重复确认，概览和趋势只计一次运行

#### Scenario: 响应丢失后重试
- **WHEN** 数据已写入而客户端未收到响应，以同一原事件重试
- **THEN** 系统识别重复且保留原身份/版本/峰值，不新增统计

#### Scenario: 存储不可用
- **WHEN** 峰值事件无法写入持久化存储
- **THEN** 响应按既有存储错误协议指示可重试，不能声称已持久化

#### Scenario: 新旧数据隔离
- **WHEN** 相同查询时间范围同时存在旧普通样本与新峰值记录
- **THEN** 运行峰值概览与趋势只使用去重后的新记录，旧表数据不计入

### Requirement: 概览统计遵循固定样本口径

系统 MUST 保留 `GET /api/v1/apps/{appId}/memory-metrics/summary`，返回 PSS/VSS/Java 堆各自的 runCount、averageBytes、p50Bytes、p90Bytes、p95Bytes、p99Bytes、status，以及查询区间和 dataSource；内存统计 MUST 删除 sampleCount 旧字段且不提供别名。每个统计值 MUST 基于过滤后去重的每轮单项峰值，按运行记录算术平均，分位数按升序值 `h=(n-1)*p` 线性插值。scene/foreground MUST 分别匹配各指标自己的峰值上下文，因此三个runCount可以不同。不得按设备、时长或采样次数加权，不得跨进程求和或由趋势分位数重算总体。

所有持久化过滤、逻辑去重和统计 MUST 在数据库完成，应用不得加载窗口内全部运行记录后聚合。查询 MUST 复用服务端时间、扫描量、内存和响应预算，超时/资源超限/存储失败 MUST 返回明确错误，不能伪装空统计或静默截断。

#### Scenario: 验证分位数和缺失样本
- **WHEN** 四轮PSS峰值为0、100、200、300，第五轮缺少PSS
- **THEN** PSS runCount=4，平均/P50=150、P90=270、P95=285、P99=297，第五轮不参与PSS统计

#### Scenario: 单样本与空指标
- **WHEN** PSS只有一轮峰值100，Java堆没有有效峰值
- **THEN** PSS五项统计均100，Java堆五项均null，各自返回runCount和状态
- **AND** 空指标 MUST 返回 runCount=0、status=no_data、统计null；非空为ok

#### Scenario: 指标分别匹配场景和前后台
- **WHEN** 同轮PSS在前台A、VSS在后台、Java堆在前台B，查询foreground=true且scene=A
- **THEN** 只有PSS贡献一轮，不能让VSS或Java堆因同轮PSS匹配而被计入

#### Scenario: 大量运行与资源拒绝
- **WHEN** 持久库存在远多于返回结果的运行记录，或者查询超过资源预算
- **THEN** 服务只接收数据库统计；预算耗尽明确失败，不全量加载记录或返回部分统计

### Requirement: 趋势与筛选使用同一时间和授权边界

系统 MUST 保留 `GET /api/v1/apps/{appId}/memory-metrics/trend`，metric仅pss/vss/java_heap，interval仅hour/day，默认pss/hour。概览与趋势 MUST 支持from/to、appVersion、osVersion、deviceModel、processName、scene、foreground；文本精确匹配，scene/foreground对应被统计指标峰值当时的上下文，其他维度使用原运行元数据。

时间 MUST 按lastSampledAt而不是上传时间或单项峰值时间进行UTC左闭右开过滤，默认最近24小时、最长31天；一轮只归属其截止时间所在小时/日桶，不按运行跨度复制。趋势 MUST 返回相交桶及runCount、五项统计和状态，空桶runCount=0、统计null；持久化分桶与聚合在数据库完成，并复用查询预算。未知参数与非法值返回400；Session/目标应用成员资格以及只读Agent既有授权 MUST 保持，App Key不得绕过查询授权，不新增内存多维下钻。

#### Scenario: 时间边界和空桶
- **WHEN** 运行截止恰好在from/to，且某小时无截止记录
- **THEN** 计入from、排除to，空小时runCount=0且统计null

#### Scenario: 最长查询窗口跨越非整点

- **WHEN** 按小时查询起点不在整点的 31 天时间窗
- **THEN** 返回的相交小时桶最多为 745 个

#### Scenario: 跨日运行延迟上传
- **WHEN** 运行第一天开始、第二天最后采样、第三天补报
- **THEN** 该记录仅归属第二天截止时间的桶，不落入第一天、上传日或各峰值时间桶

#### Scenario: 筛选进程和前后台
- **WHEN** 查询指定processName和foreground=false
- **THEN** 只统计该原进程且各自峰值发生于后台的指标，未指定条件不限制

#### Scenario: 非法查询和越权
- **WHEN** 请求32/64位参数、非法metric、超过31天或调用者无目标应用权限
- **THEN** 参数错误400，未认证/越权沿用既有授权错误，不泄露其他应用数据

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
