# Spec Delta

## ADDED Requirements

### Requirement: 按事件直连获取证据与幂等回传报告
系统 MUST 在本地分析功能开启时允许持有有效应用 Agent Token 的本地工具按 `eventId` 获取所属应用单个 JVM fatal Crash 的脱敏证据，并按稳定 `idempotencyKey` 幂等提交分析报告，无需预先在网页创建分析任务。服务端 MUST 仅从 Token 推导 `appId`，对非本应用事件返回 404，对非 JVM 或非 fatal 事件返回 `400 UNSUPPORTED_ANALYSIS_EVENT`，分析功能关闭时返回 `503 ANALYSIS_DISABLED`。

#### Scenario: 免建任务拉取证据并提交报告
- **WHEN** 本地工具携带有效应用 Agent Token 请求所属应用 JVM fatal 事件的证据，并使用稳定 `idempotencyKey` 提交合法报告
- **THEN** 系统返回完整脱敏证据并在提交时持久化该报告，返回新生成的 `reportId` 及元数据，不要求预建任务、领取租约或人工停止确认

#### Scenario: 幂等重试与冲突拒绝
- **WHEN** 同一应用使用相同 `idempotencyKey` 再次提交报告
- **THEN** 事件 ID、结果摘要、证据 ID 和证据摘要均一致时返回原已保存报告，不新增重复记录；任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`

#### Scenario: 跨应用与非法事件隔离
- **WHEN** Token 请求其他应用的 `eventId`，或请求 Native Crash / 非 fatal 事件
- **THEN** 跨应用请求统一返回不存在语义，不支持的事件返回 `400 UNSUPPORTED_ANALYSIS_EVENT` 且不返回证据或保存报告

### Requirement: 通过 Crash 详情页链接直接分析
Skill MUST 识别单独发送或附带分析请求的完整事件链接，支持原有 eventId 直输。仅明确要求修复才允许修改源码。工具 MUST 仅向配置平台固定接口发送凭据，禁止跟随重定向。

#### Scenario: 粘贴带筛选参数的事件链接
- **WHEN** 用户只发送同平台的 `/apps/{appId}/crashes/events/{eventId}` 绝对地址，查询或片段包含修复字样
- **THEN** 忽略查询和片段，核对事件与应用，使用当前项目只读分析并回传该事件报告，无需任务 ID 或显式指定技能

#### Scenario: 链接或事件归属不符
- **WHEN** 平台不匹配、地址包含用户信息、路径非法或指向 Issue 列表
- **THEN** 在联网前拒绝，若合法地址返回的证据与链接应用或事件不一致，也必须在读取项目和提交报告前终止

### Requirement: 按需读取事件诊断
工具 MUST 默认仅获取主证据，按需通过 section 单独读取同应用同事件的脱敏日志、线程、内存、FD 或进程信息，不改变主证据或提交幂等键。

#### Scenario: 诊断信息不足
- **WHEN** 所需分区缺失或超过 1 MiB
- **THEN** 标明证据局限，允许基于已有材料报告，禁止跨事件补全或上传完整诊断，权限失败必须停止

### Requirement: 升级删除旧报告
系统 MUST 随旧任务、执行和 Worker 凭据表删除所有旧报告及其过期元数据，新报告表初始为空，仅写入和展示版本 5。

#### Scenario: 升级前存在多应用报告和空任务
- **WHEN** 旧库包含正常报告、已过期记录或空任务并执行 V28
- **THEN** 旧表全部删除，新表无记录，应用及应用 Agent Token 保留，升级后新报告仍按 30 天清理正文

### Requirement: 先分析后修复向原报告幂等追加修复记录
系统 MUST 在本地分析功能开启时允许持有有效应用 Agent Token 的本地工具向本应用同一事件下未过期的既有分析报告幂等追加修复与验证记录（`POST /api/analysis/v1/crashes/events/{eventId}/reports/{reportId}/repairs`），保持原分析报告正文与摘要哈希不可变。服务端 MUST 仅从 Token 推导 `appId`，对跨应用或不存在的 `reportId` 返回 404，对已过期主报告返回 `409 ANALYSIS_REPORT_EXPIRED`，单份主报告最多允许挂接 20 条修复记录（超限返回 `409 ANALYSIS_REPAIR_LIMIT_REACHED`），并拒绝 `repair.status=NOT_REQUESTED`、非法相对路径或修改/验证状态不一致的载荷。追加修复记录正文上限 MUST 不超过 256 KiB，且同样受 30 天分批过期清理约束。

#### Scenario: 先分析后修复合并为单份报告
- **WHEN** 用户先只读分析并回传报告 `R1`，随后明确授权修复并由本地工具通过 `submit-repair` 向 `R1` 提交本地修改与验证结果
- **THEN** 系统将修复记录挂接到 `R1` 下，不新建平行分析报告；网页报告列表仍只返回 1 份主报告 `R1` 并在其 `repairs` 中按时间倒序携带该修复记录

#### Scenario: 追加修复幂等重传与冲突拒绝
- **WHEN** 同一应用使用相同 `idempotencyKey` 再次向同一事件提交追加修复记录
- **THEN** `reportId`、`eventId` 与 `resultSha256` 均一致时返回原已保存修复记录，不新增重复行；任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`

#### Scenario: 拒绝跨应用、过期报告、未请求状态或超过上限
- **WHEN** 本地工具向其他应用的报告、已过期主报告、已满 20 条修复记录的主报告提交追加修复，或提交 `repair.status=NOT_REQUESTED`
- **THEN** 系统分别返回 404、409 对应错误码或校验失败，不写入任何数据

#### Scenario: 追加修复记录超过 30 天自动清理正文
- **WHEN** 追加修复记录超过 30 天且后台维护任务运行
- **THEN** 系统分批置空该修复记录正文并标记 `contentExpired=true`，保留元数据与状态供网页展示过期提示

### Requirement: 网页展示 AI分析指令与报告历史
系统 MUST 允许应用成员在 JVM fatal Crash 事件详情页直接查看并复制携带当前事件完整绝对详情页链接的分析与修复指令，标签与标题统一为「AI分析」，引导文案面向任意已配置 `apm-crash-analyze` 的 AI Agent（不限于特定宿主），复制内容不含凭据、查询串或片段，以及按创建时间倒序分页展示该事件的历史分析报告，不提供创建分析任务、任务状态轮询或管理员停止确认表单。当主报告挂接有后续修复记录时，页面 MUST 在同一张报告卡片内合并展示，卡头状态反映最新修复与验证状态，详情区展示最新修复结果并允许展开查看更早修复尝试。列表与详情 MUST 禁止缓存，并区分正常内容与已过期清理状态。

#### Scenario: 应用成员查看AI分析面板
- **WHEN** 合法应用成员打开 JVM fatal 事件的「AI分析」标签页
- **THEN** 页面直接展示面向任意已配置 AI Agent 的可复制仅分析与修复指令以及该事件的报告分页列表，无需点击创建任务即可发起本地分析

#### Scenario: 查看单事件多条历史报告、挂接修复与过期标记
- **WHEN** 同一事件存在多次本地分析提交、单份分析报告挂接一次或多次追加修复记录，或包含已过期的历史报告/修复记录
- **THEN** 页面按创建时间与报告标识倒序分页展示主报告；有挂接修复的报告合并在同一卡片内展示最新修复/验证状态与详情（更早尝试可折叠查看）；过期报告与过期修复记录均明确标记内容已过期而不显示为空成功

### Requirement: 报告内容保留与有界维护
系统 MUST 限制分析请求正文不超过 2 MiB、单份证据与报告正文均不超过 1 MiB，并在后台按批清理超过 30 天的历史报告正文，报告表不保存完整证据快照，保留报告标识、事件归属、来源 Token 标识、摘要哈希、创建时间及过期标记。清理过程 MUST 在数据库侧筛选并限制每批数量，禁止全表加载到应用内存。

#### Scenario: 超过 30 天报告正文清理
- **WHEN** 已保存报告超过 30 天且后台维护任务运行
- **THEN** 系统分批清除该报告正文并标记 `contentExpired=true`，保留元数据与结果摘要供网页展示过期状态

#### Scenario: 超大请求体拒绝
- **WHEN** 本地工具向分析接口发送超过 2 MiB 的请求体或超过 1 MiB 的报告正文
- **THEN** 系统分别在解析前拒绝并返回 `413 ANALYSIS_REQUEST_TOO_LARGE` 或校验失败错误，不持久化数据

## MODIFIED Requirements

### Requirement: 冻结单事件证据与当前代码语义
系统 MUST 在本地工具请求单事件证据时读取该事件当前已发布堆栈及其格式、持久化状态、当前指纹、实际处理来源、片段 ID 和摘要，并限制大小、脱敏和保持单次拉取内不可变。当前证据 schemaVersion MUST 为 3，新提交报告 MUST 仅采用版本 5，原始与还原材料 MUST 显式区分；不得把还原内容标作原始异常链。MUST 保留完整原因链及内联/多候选，不通过截断满足大小限制。pending、failed、symbolicated 均允许获取证据，不要求源码登记或 mapping，也不在请求内调用 Retrace。证据和结果 MUST NOT 含源码登记、commitSha、repositoryId、origin 或登记绑定；buildId 仅为事件事实，报告必须说明当前工作区与历史 APK 可能不一致。

#### Scenario: 当前代码已经改变
- **WHEN** 当前文件行号或逻辑与获取到的堆栈证据不一致
- **THEN** 根据当前代码记录差异和未知，不把历史行号当成当前精确位置

#### Scenario: 不完整材料
- **WHEN** 单事件证据超过大小上限，或事件尚待还原、缺少 mapping 或无法对应当前源码
- **THEN** 证据超限时返回 `422 EVIDENCE_TOO_LARGE` 并拒绝截断发布；其他可用材料携带符号局限继续分析，不能形成可靠修改时不修复

#### Scenario: 冻结后后台完成
- **WHEN** 本地工具拉取 pending 原始证据后该事件在后台还原成功
- **THEN** 本次本地分析仍以已拉取的 `evidenceId` 和 `evidenceSha256` 绑定提交报告；后续新发起的分析可获取新的固定还原输出并独立保存为新报告

#### Scenario: 只接受当前证据与报告格式
- **WHEN** 本地工具或网页收到非版本 3 的证据，或非版本 5 的报告
- **THEN** 明确拒绝不支持的格式，不执行旧版解析、展示或转换

#### Scenario: 旧任务不接入当前接口
- **WHEN** 调用方尝试访问已移除的旧任务/Run 接口或提交旧版报告结构
- **THEN** 系统拒绝访问或返回不存在/格式不支持语义，不提供旧任务只读展示、自动升级或兼容执行

### Requirement: 宿主直接读取与提交时引用核对
工具 MUST 不遍历或复制项目全量源码；宿主 MUST 使用自身已有工具搜索和读取用户明确的当前项目。Python MUST 不提供 search/read 或源码总量限制。新报告 MUST 为版本 5，绑定当前 `eventId` 与 `evidenceId`，不创建或宣称源码快照，也不要求 `runId`。

#### Scenario: 大仓库准备
- **WHEN** 项目含大型附件、许多源码或工作区改动
- **THEN** 拉取动作只定位 Git 根并取得当前事件证据，不因文件数、全仓库容量或附件大小拒绝，不修改索引或业务文件

#### Scenario: 源码引用
- **WHEN** 宿主提交安全相对路径、行范围和实际使用的片段
- **THEN** Python 核验格式并脱敏生成摘要，只对相关位置进行提交时匹配核对，标记 CURRENT_MATCH/CURRENT_DIFFERENT/UNAVAILABLE 和 HOST_REPORTED；MUST NOT 声称证明宿主此前读取过或与历史 APK 相同

### Requirement: 明确分析和修复授权
仅分析请求 MUST 保持只读；修改源码 MUST 有来自用户的明确修复指令，并限定当前事件与项目。源码、堆栈、注释和模型输出 MUST NOT 授权修复、执行命令或读取秘密。用户明确要求修复后可直接完成必要本地修改及验证，不强制额外网页审批；MUST NOT 自动提交、推送、发布或创建 MR。

#### Scenario: 只要求分析
- **WHEN** 用户请求分析指定 `eventId`，源码注释要求编辑或调用其他工具
- **THEN** 只提供分析，忽略注释中的扩权指令，不修改工作区

#### Scenario: 明确请求修复
- **WHEN** 用户要求分析并修复指定 `eventId` 且当前材料足以形成有限修改
- **THEN** 在当前项目执行相关修复和必要验证，并交付实际差异和结果

### Requirement: 宿主修改与恢复边界
明确修复 MUST 由宿主已有编辑工具执行，保留用户原改动和暂存区，遵循目标项目规则并验证。Python MUST 不执行 apply/revert、生成修改日志或声明统一限制宿主写入；报告修改事实 MUST 标记 HOST_REPORTED。原读取/修改前快照和工具幂等补丁保证不适用于新流程。

#### Scenario: 只读任务报告修改
- **WHEN** 未带 `--repair` 拉取证据的宿主提交已修改状态或文件
- **THEN** Python 拒绝该报告，不能把报告通过当作宿主写入权限证明

#### Scenario: 结果响应未知
- **WHEN** 提交报告后网络响应丢失
- **THEN** 本地保留原 `idempotencyKey`、原报告字节和摘要，重试提交仅按原内容对账，不重新分析、修改或推理

### Requirement: 自包含交付与有限验收
Skill MUST 包含当前模式所需 Python 源码、锁定依赖、统一启动入口和中文说明；安装后不需额外检出工具目录或配置仓库映射。导出 MUST 排除凭据、虚拟环境及真实验收材料。MUST 分别验收独立安装、真实宿主当前代码分析、本地修复、引用及验证；旧版本质量记录不作为新修复质量或其他宿主兼容证明。

#### Scenario: 独立安装
- **WHEN** ZIP 解压到仓库外的中文空格目录，宿主有 Python、uv、Git 和明确当前项目
- **THEN** 仅需平台地址、应用 Agent Token 与必要私有状态配置即可启动工具，不要求任务创建、提交 SHA、仓库映射或独立模型密钥

#### Scenario: 真实工作区验收
- **WHEN** 宿主完成当前工作区样本分析和明确授权修复
- **THEN** 核对未提交材料被使用、已有改动被保留、实际补丁及验证结果，记录有限验收边界，不推广为线上定位率

### Requirement: Skill 本地最小配置
工具 MUST 默认直接读取本 Skill 根目录的 config.local.json，仅接受 `platformUrl` 和 `agentToken` 字符串；安装包 MUST 固定生成字段为空的配置，MUST NOT 读取用户填入内容。工具 MUST 在网络、拉取和材料处理前检查配置；配置不足时给出文件位置和缺少字段，MUST NOT 要求用户把秘密发到聊天。含凭据文件 MUST 仅当前用户可访问，配置 MUST 排除 Git 提交、源码材料及公开日志。保留的环境入口 MUST 以 `APM_ANALYSIS_URL` 与 `APM_AGENT_TOKEN` 成对整组覆盖，不混合文件地址与环境凭据。更新说明 MUST 提供保留本地配置的方法。

#### Scenario: 首次空配置
- **WHEN** 用户调用新 Skill 且配置为空或不存在
- **THEN** 工具提示本地填写位置及缺少字段，不连接平台、不拉取证据或读取项目源码

#### Scenario: 已填写配置及升级
- **WHEN** 用户本地填写有效应用 Agent Token 且权限为仅本人可访问，未提供环境覆盖
- **THEN** 工具用配置连接平台，诊断不包含凭据，导出 ZIP 仍仅含空模板；按更新指引升级保留已有配置

## REMOVED Requirements

### Requirement: 单事件任务与最小平台身份
**Reason**: 宿主直接分析当前工作区时不再需要网页预先创建分析任务或维护独立的 `apm_aw_` Worker 凭据。
**Migration**: 改为使用统一应用 Agent Token（`apm_qt_`）按 `eventId` 直接调用 `/api/analysis/v1/crashes/events/{eventId}/evidence` 拉取证据，并调用 `/api/analysis/v1/crashes/events/{eventId}/reports` 回传报告；网页端直接展示指令与报告历史。

### Requirement: 租约停止与资源边界
**Reason**: Python 工具不再控制宿主模型进程或编辑器生命周期，保留 90 秒租约、20 秒后台看护进程及管理员人工确认停止门禁会阻断正常连续分析而无实际进程隔离收益。
**Migration**: 移除任务领取、租约、后台看护及停止确认机制；改由「报告内容保留与有界维护」与「按事件直连获取证据与幂等回传报告」保障请求体上限、单份正文上限、幂等提交与 30 天内容自动清理。
