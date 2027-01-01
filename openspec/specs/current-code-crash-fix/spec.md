# 当前代码崩溃分析与修复规范

## Purpose

让应用成员通过单次 JVM 崩溃事件和当前本地项目工作区完成分析及明确授权的修复，无需登记 APK 对应提交；保护已有代码修改，保留可核验的材料、变更、验证结果与可靠任务恢复。

## Requirements

### Requirement: 冻结单事件证据与当前代码语义
系统 MUST 按 `eventType`（`crash`、`anr`、`jank`、`memory-leak`）读取单事件当前已发布现场、符号化状态、指纹/签名、处理来源、主证据片段集合及摘要，限制大小、脱敏且单次拉取内不可变。当前证据 `schemaVersion` MUST 为 `4`、主报告与追加修复 MUST 为版本 `6`（均含 `eventType`），原始与还原材料显式区分且不截断。`crash` 覆盖 JVM/Native fatal，`pending`/`failed`/`symbolicated` 与帧混合状态均可拉取，不要求源码登记或 mapping/SO 完备，不在请求内触发符号化。证据与结果 MUST NOT 含源码登记绑定；`buildId` 仅为事件事实，报告须明示工作区与历史 APK 可能不一致。

#### Scenario: 当前代码已经改变
- **WHEN** 当前文件行号、调用树、C/C++ 实现或引用链与获取到的事件证据不一致
- **THEN** 根据当前代码记录差异和未知，不把历史位置当成当前精确位置

#### Scenario: 不完整材料
- **WHEN** 单事件证据超过大小上限，或事件尚待符号化、缺少 mapping/SO、卡顿采样覆盖率不足、内存报告不含泄漏路径或无法对应当前源码
- **THEN** 证据超限时返回 `422 EVIDENCE_TOO_LARGE` 并拒绝截断发布；其他可用材料携带对应局限继续分析，不能形成可靠修改时不修复

#### Scenario: 冻结后后台完成
- **WHEN** 本地工具拉取 `pending` 原始证据后该事件在后台完成符号化还原
- **THEN** 本次本地分析仍以已拉取的 `evidenceId` 和 `evidenceSha256` 绑定提交报告；后续新发起的分析可获取新的固定还原输出并独立保存为新报告

#### Scenario: 只接受当前证据与报告格式
- **WHEN** 本地工具或网页收到非版本 `4` 的证据，或非版本 `6` 的主报告/追加修复记录
- **THEN** 明确拒绝不支持的格式，不执行旧版（如版本 `3`/`5`）解析、展示或转换

#### Scenario: 旧任务不接入当前接口
- **WHEN** 调用方尝试访问已移除的旧任务/Run 接口、旧仅 Crash 路径或提交旧版报告结构
- **THEN** 系统拒绝访问或返回不存在/格式不支持语义，不提供旧任务或旧版报告的只读展示、自动升级或兼容执行

### Requirement: 当前项目定位与未提交代码
本地工具 MUST 从宿主当前工作目录确定当前 Git 项目根目录，并支持用户明确指定目标项目。MUST NOT 根据 Skill 安装位置、固定 performance 名称或远端地址推测项目；MUST NOT 要求 repositories.json、仓库映射环境变量、提交 SHA 或联网获取代码。当前材料 MUST 包括已跟踪文件的未提交内容和未忽略普通源码；目录不明确时失败并请求项目位置，不能扫描其他项目。

#### Scenario: 含未提交修改
- **WHEN** 目标项目存在修改中的 Kotlin 文件和未忽略的新测试文件
- **THEN** 分析材料使用这些实际文件内容，保持工作区与暂存区，不切换分支或重置文件

#### Scenario: 全局安装及项目外运行
- **WHEN** Skill 为全局安装且宿主工作目录不属于 Git 项目，未明确提供目标项目
- **THEN** 不把 Skill 目录或历史路径当目标，要求明确项目位置

### Requirement: 宿主直接读取与提交时引用核对
工具 MUST 不遍历或复制项目全量源码；宿主 MUST 使用自身已有工具搜索和读取用户明确的当前项目（包含 Kotlin/Java 与 Native C/C++ 等受支持文本源码）。Python MUST 不提供 search/read 或源码总量限制。新报告 MUST 为版本 `6`，绑定当前 `eventType`、`eventId` 与 `evidenceId`（`execution.toolVersion=0.7.0`），不创建或宣称源码快照，也不要求 `runId`。

#### Scenario: 大仓库准备
- **WHEN** 项目含大型附件、许多源码或工作区改动
- **THEN** 拉取动作只定位 Git 根并取得当前事件证据，不因文件数、全仓库容量或附件大小拒绝，不修改索引或业务文件

#### Scenario: 源码引用
- **WHEN** 宿主提交安全相对路径（如 Java/Kotlin/C/C++/XML 等非二进制非凭据文本文件）、行范围和实际使用的片段
- **THEN** Python 核验格式并脱敏生成摘要，只对相关位置进行提交时匹配核对，标记 `CURRENT_MATCH`/`CURRENT_DIFFERENT`/`UNAVAILABLE` 和 `HOST_REPORTED`；MUST NOT 声称证明宿主此前读取过或与历史 APK 相同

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

### Requirement: 分开记录分析修复和验证
报告 MUST 保存本次宿主分析依据、源码引用、未知项，并分别记录修复状态、修改文件与必要摘要、验证命令及实际结果。分析报告保存成功 MUST NOT 代表补丁已经生效或问题已解决。未执行的验证 MUST 明示未验证；宿主执行的测试结果 MUST 标为宿主报告，不能冒充服务端独立核验。工具 MUST NOT 声称独立验证宿主测试、完整补丁或验证后工作区一致性。MUST NOT 回传本地绝对路径、秘密、完整原始日志或整个仓库。

#### Scenario: 测试失败或未运行
- **WHEN** 修改已写入但测试失败、环境缺失或尚未执行
- **THEN** 分开呈现代码修改与失败/未验证状态，不声称修复验证通过

#### Scenario: 本地修改成功但回传失败
- **WHEN** 本地修改和验证完成，结果回传网络未知
- **THEN** 本地说明实际修改事实，平台不显示未确认成功，保持原 Run 恢复材料

### Requirement: 自包含交付与有限验收
统一 Skill（`apm-analyze`，版本 `0.7.0`）MUST 包含当前模式所需 Python 源码、锁定依赖、统一启动入口、精简主 `SKILL.md`、按事件类型拆分的 `references/{crash,anr,jank,memory-leak}.md` 渐进式分析指引和中文说明；安装后不需额外检出工具目录或配置仓库映射。导出 MUST 严格按公开白名单执行并排除凭据、虚拟环境及真实验收材料。MUST 分别验收独立安装、五类单事件取证/回传闭环及真实宿主工作区分析与可选修复；旧版本质量记录不作为新版本或其他宿主兼容证明。

#### Scenario: 独立安装
- **WHEN** `apm-analyze` ZIP 解压到仓库外的中文空格目录，宿主有 Python、uv、Git 和明确当前项目
- **THEN** 仅需平台地址、应用 Agent Token 与必要私有状态配置即可启动工具，自动按事件类型加载对应分析指引，不要求任务创建、提交 SHA、仓库映射或独立模型密钥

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

### Requirement: 按事件直连获取证据与幂等回传报告
系统 MUST 在本地分析开启时允许有效应用 Agent Token 按 `eventType`（`crash`、`anr`、`jank`、`memory-leak`）与 `eventId` 直连获取脱敏主证据（`GET /api/analysis/v1/{eventType}/events/{eventId}/evidence`）并按稳定 `idempotencyKey` 幂等提交报告（`POST /api/analysis/v1/{eventType}/events/{eventId}/reports`），无需预建任务。服务端仅从 Token 推导 `appId`：跨应用返回 `404 EVENT_NOT_FOUND`，未知 `eventType` 返回 `400 INVALID_PARAMETER`，非 fatal 或缺主栈 Crash 返回 `400 UNSUPPORTED_ANALYSIS_EVENT`，功能关闭返回 `503 ANALYSIS_DISABLED`；`candidates[].evidenceRefs` MUST 属于该事件实际主证据片段 ID。

#### Scenario: 免建任务拉取证据并提交报告
- **WHEN** 本地工具携带有效应用 Agent Token 分别请求所属应用 JVM fatal Crash、Native fatal Crash、ANR、Jank 或 Memory Leak 事件的证据，并使用稳定 `idempotencyKey` 提交合法版本 `6` 报告
- **THEN** 系统返回对应事件类型的 `schemaVersion=4` 完整脱敏主证据（含实际片段 ID），并在提交时持久化该报告，返回新生成的 `reportId` 及元数据，不要求预建任务、领取租约或人工停止确认

#### Scenario: 幂等重试与冲突拒绝
- **WHEN** 同一应用使用相同 `idempotencyKey` 再次提交报告
- **THEN** `eventType`、`eventId`、`resultSha256`、`evidenceId` 和 `evidenceSha256` 均一致时返回原已保存报告，不新增重复记录；任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`

#### Scenario: 跨应用与非法事件隔离
- **WHEN** Token 请求其他应用的事件、传入未知 `eventType`、请求非 fatal Crash，或提交的 `candidates[].evidenceRefs` 引用了不属于该事件主证据的片段 ID
- **THEN** 跨应用返回不存在语义，未知类型或非 fatal 返回 400 错误，非法片段引用返回 `409 ANALYSIS_REFERENCE_INVALID`，均不返回证据或保存报告

### Requirement: 通过 Crash 详情页链接直接分析
Skill MUST 识别单独发送或附带分析请求的受支持事件详情页完整链接并自动推导 `eventType` 与 `eventId`：支持 4 类规范详情页链接（`/apps/{appId}/crashes/events/{eventId}`、`/apps/{appId}/anrs/events/{eventId}`、`/apps/{appId}/janks/events/{eventId}`、`/apps/{appId}/memory-leaks/reports/{eventId}`），同时兼容 Crash/ANR/Jank 问题详情页携带单个合法 `eventId` 查询参数的地址栏链接（`/apps/{appId}/crashes|anrs|janks/issues/{fingerprint}?eventId={eventId}`）。除以下唯一匹配场景外，传裸 `eventId` 时 MUST 通过 `--type crash|anr|jank|memory-leak` 显式指定事件类型。仅明确要求修复才允许修改源码。工具 MUST 仅向配置平台固定接口发送凭据，禁止跟随重定向。

#### Scenario: 粘贴带筛选参数的事件链接
- **WHEN** 用户发送同平台的规范事件详情页链接，或发送同平台 `/apps/{appId}/anrs/issues/{fingerprint}?eventId={eventId}` 且查询或片段包含其他筛选参数或修复字样
- **THEN** 工具准确提取 `appId`、`eventType` 与 `eventId`，忽略无关查询参数和片段，核对事件与应用归属后使用当前项目只读分析并回传该事件报告，无需任务 ID 或显式指定技能

#### Scenario: 主报告提交按唯一状态推断类型
- **WHEN** 使用 `submit` 传入裸 ID 并省略 `--type`
- **THEN** 仅同平台本地恰有一个匹配事件类型时自动推断，多类型或无匹配时联网前要求显式指定类型

#### Scenario: 裸事件 ID 显式指定类型与缺失类型拒绝
- **WHEN** 用户使用 `fetch` 传入裸 `eventId` 时指定 `--type jank` 或省略 `--type`
- **THEN** 指定合法 `--type` 时按对应事件类型直连取证；省略或传入未知 `--type` 时在联网前明确拒绝并提示

#### Scenario: 链接或事件归属不符
- **WHEN** 平台不匹配、地址包含用户信息、路径非法、指向不含 `eventId` 的问题页或事件列表页
- **THEN** 在联网前拒绝；若合法地址返回的证据与链接 `appId`、`eventType` 或 `eventId` 不一致，也必须在读取项目和提交报告前终止

### Requirement: 按需读取事件诊断
工具 MUST 默认仅获取主证据，按需通过 `--section` 单独读取同应用同事件允许的脱敏补充分区，不改变主证据或提交幂等键：
- `crash`（JVM fatal）：`logcat`、`threads`、`memory`、`fd`、`process`
- `crash`（Native fatal）：`aux-threads`、`logcat`、`threads`、`memory`、`fd`、`process`
- `anr`：`trace`、`dispatch-timeline`、`logcat`、`threads`、`memory`、`fd`、`process`
- `jank`：`sample-slices`
- `memory-leak`：`running-info`、`leak-objects`、`class-infos`、`threads`、`raw-report`

#### Scenario: 按事件类型读取按需补充分区
- **WHEN** 宿主在分析 ANR、Jank、Native Crash 或 Memory Leak 过程中按需请求该事件类型白名单内的单个 `section`
- **THEN** 服务端返回同应用同事件的对应脱敏分区 JSON 及摘要头；请求不属于该事件类型白名单的 `section` 时返回 `400 INVALID_PARAMETER`

#### Scenario: 诊断信息不足
- **WHEN** 所需分区缺失或超过 1 MiB
- **THEN** 分别返回 `404 SECTION_UNAVAILABLE` 或 `422 EVIDENCE_TOO_LARGE`，工具标明证据局限，允许基于已有材料报告，禁止跨事件补全或上传完整诊断，权限失败必须停止

### Requirement: 升级删除旧报告
系统 MUST 通过新增数据库迁移删除旧 `crash_analysis_report_repair` 与 `crash_analysis_report` 表及其全部历史测试报告，新建通用多事件 `analysis_report`（含 `event_type` 列且 `fingerprint` 允许为空）与 `analysis_report_repair` 表；新表初始为空，仅写入和展示版本 `6`，保留应用及应用 Agent Token。

#### Scenario: 升级前存在多应用报告和空任务
- **WHEN** 旧库包含多应用历史 `crash_analysis_report` 与 `crash_analysis_report_repair` 记录并执行 `V30` 迁移
- **THEN** 旧表全部删除，新通用表创建完成且无历史记录，应用及 `app_query_token` 保持不变，新写入报告与修复记录继续按 30 天分批清理正文

### Requirement: 先分析后修复向原报告幂等追加修复记录
系统 MUST 在本地分析功能开启时允许持有有效应用 Agent Token 的本地工具向本应用同一事件类型与同一事件下未过期的既有分析报告幂等追加修复与验证记录（`POST /api/analysis/v1/{eventType}/events/{eventId}/reports/{reportId}/repairs`），保持原分析报告正文与摘要哈希不可变。服务端 MUST 仅从 Token 推导 `appId`，对跨应用、事件类型不匹配或不存在的 `reportId` 返回 `404 REPORT_NOT_FOUND`，对已过期主报告返回 `409 ANALYSIS_REPORT_EXPIRED`，单份主报告最多允许挂接 20 条修复记录（超限返回 `409 ANALYSIS_REPAIR_LIMIT_REACHED`），并拒绝 `repair.status=NOT_REQUESTED`、非法相对路径或修改/验证状态不一致的载荷。追加修复记录正文采用版本 `6`（含 `eventType`）、上限不超过 256 KiB，且同样受 30 天分批过期清理约束。

#### Scenario: 先分析后修复合并为单份报告
- **WHEN** 用户对任意受支持事件（Crash/ANR/Jank/Memory Leak）先只读分析并回传报告 `R1`，随后明确授权修复并由本地工具通过 `submit-repair` 向 `R1` 提交本地修改与验证结果
- **THEN** 系统将修复记录挂接到 `R1` 下，不新建平行分析报告；网页报告列表仍只返回 1 份主报告 `R1` 并在其 `repairs` 中按时间倒序携带该修复记录

#### Scenario: 追加修复幂等重传与冲突拒绝
- **WHEN** 同一应用使用相同 `idempotencyKey` 再次提交追加修复记录
- **THEN** `eventType`、`reportId`、`eventId` 与 `resultSha256` 均一致时返回原已保存修复记录，不新增重复行；任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`

#### Scenario: 拒绝跨应用、过期报告、未请求状态或超过上限
- **WHEN** 本地工具向其他应用的报告、其他 `eventType` 的报告、已过期主报告、已满 20 条修复记录的主报告提交追加修复，或提交 `repair.status=NOT_REQUESTED`
- **THEN** 系统分别返回 404、409 对应错误码或校验失败，不写入任何数据

#### Scenario: 追加修复记录超过 30 天自动清理正文
- **WHEN** 追加修复记录超过 30 天且后台维护任务运行
- **THEN** 系统分批置空该修复记录正文并标记 `contentExpired=true`，保留元数据与状态供网页展示过期提示

### Requirement: 网页展示 AI分析指令与报告历史
系统 MUST 允许应用成员在 JVM fatal Crash、Native fatal Crash、ANR、Jank 与 Memory Leak（含独立报告详情页与问题详情页内嵌报告视图）的事件详情页统一通过「AI分析」标签页查看并复制携带当前事件完整规范绝对详情页链接的分析与修复指令；引导文案 MUST 面向任意已配置 `apm-analyze` 的 AI Agent 并按事件类型给出准确中文指令，复制内容不含凭据、查询串或片段；同时按创建时间与报告标识倒序分页展示该事件的历史分析报告（`GET /api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports`），不提供创建分析任务、任务状态轮询或管理员停止确认表单。当主报告挂接有后续修复记录时，页面 MUST 在同一张报告卡片内合并展示，卡头状态反映最新修复与验证状态，详情区展示最新修复结果并允许展开查看更早修复尝试。列表与详情 MUST 禁止缓存，并区分正常内容与已过期清理状态。

#### Scenario: 应用成员查看AI分析面板
- **WHEN** 合法应用成员打开 JVM fatal Crash、Native fatal Crash、ANR、Jank 或 Memory Leak 报告详情的「AI分析」标签页
- **THEN** 页面直接展示面向 `apm-analyze` 的可复制「仅分析」与「分析并修复」指令（含该事件规范绝对链接）以及该事件的分页历史报告，无需预建任务即可发起本地分析；非 fatal Crash 不显示该标签页

#### Scenario: 查看单事件多条历史报告、挂接修复与过期标记
- **WHEN** 同一事件存在多次本地分析提交、单份分析报告挂接一次或多次追加修复记录，或包含已过期的历史报告/修复记录
- **THEN** 页面按创建时间与报告标识倒序分页展示主报告；有挂接修复的报告合并在同一卡片内展示最新修复/验证状态与详情（更早尝试可折叠查看）；过期报告与过期修复记录均明确标记内容已过期而不显示为空成功

### Requirement: 网页端下载统一 AI 分析 Skill 安装包
系统 MUST 提供受登录网页会话保护的统一 Skill 安装包下载入口（`GET /api/v1/agent-skills/apm-analyze/download`），不受本地分析开关关闭拦截。服务端 MUST 基于构建期按公开白名单生成的模板 ZIP，在内存中为 `apm-analyze/config.local.json` 预填与当前访问站点来源一致的 `platformUrl` 并固定将 `agentToken` 留空，保留 `0600` 权限，拒绝非法或不同源的显式 `platformUrl` 参数且不记录原始 URL 日志。

#### Scenario: 登录用户从应用设置下载预填地址的安装包
- **WHEN** 已登录成员在应用设置页点击「下载 AI 分析 Skill」
- **THEN** 系统返回 `apm-analyze-<版本>.zip` 附件，包内 `apm-analyze/config.local.json` 预填当前站点 `platformUrl`、`agentToken` 为空且权限为 `0600`，同时包含 `SKILL.md` 与全部事件类型专项参考文档

#### Scenario: 未登录或传入跨源平台地址被拒绝
- **WHEN** 未登录客户端请求下载入口，或已登录用户传入格式非法、重复参数或协议/主机/端口与当前站点不一致的 `platformUrl`
- **THEN** 系统分别返回 `401 AUTH_REQUIRED` 或 `400 INVALID_PLATFORM_URL` / `400 INVALID_PARAMETER`，不返回安装包且拒绝日志不输出原始 URL

### Requirement: 报告内容保留与有界维护
系统 MUST 限制分析请求正文不超过 2 MiB、单份证据与报告正文均不超过 1 MiB，并在后台按批清理超过 30 天的历史报告正文，报告表不保存完整证据快照，保留报告标识、事件归属、来源 Token 标识、摘要哈希、创建时间及过期标记。清理过程 MUST 在数据库侧筛选并限制每批数量，禁止全表加载到应用内存。

#### Scenario: 超过 30 天报告正文清理
- **WHEN** 已保存报告超过 30 天且后台维护任务运行
- **THEN** 系统分批清除该报告正文并标记 `contentExpired=true`，保留元数据与结果摘要供网页展示过期状态

#### Scenario: 超大请求体拒绝
- **WHEN** 本地工具向分析接口发送超过 2 MiB 的请求体或超过 1 MiB 的报告正文
- **THEN** 系统分别在解析前拒绝并返回 `413 ANALYSIS_REQUEST_TOO_LARGE` 或校验失败错误，不持久化数据
