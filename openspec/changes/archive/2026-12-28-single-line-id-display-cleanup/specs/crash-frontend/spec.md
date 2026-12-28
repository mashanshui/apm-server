# crash-frontend Spec Delta

## MODIFIED Requirements

### Requirement: Crash 事件详情和堆栈展示
前端 MUST 展示单事件的发生/接收时间、包名、版本、构建、渠道、环境、系统、设备、会话、异常类型、页头当前指纹和持久化还原状态；不再重复展示正文 `appId` 与网格指纹，也不展示内部 `symbolFileId` 与 `SHA-256`（仅保留符号表修订号）。保留的 ID 与构建串 MUST 单行省略展示并支持深色悬浮气泡与统一复制图标。JVM 主异常 MUST 只解析当前 stack 契约，删除旧版双份切换与解析分支，安全呈现原因链、内联和多候选，并展示失败原因与处理时间；mapping 删除后已成功结果仍可查看。管理员 MUST 可从未完成 JVM 事件进入带 `appVersion`、mapping 类型及原 `buildId` 的管理入口；不支持格式 MUST 报协议错误。

详情 MUST 增加独立诊断区域，显示崩溃线程、其他线程及各自堆栈、日志、内存、FD 和运行环境，保持主异常与辅助线程状态分开；已还原辅助线程仅展示可读 mapping 修订号，不展示内部 `symbolFileId` 与 `SHA-256`。

#### Scenario: 查看原始堆栈事件
- **WHEN** JVM 事件状态为 pending 或 failed
- **THEN** 展示已存原始异常链、等待或失败原因，以及可用诊断，允许按角色进入 JVM 分析任务，不在详情触发同步还原

#### Scenario: 查看不存在或无权限的事件
- **WHEN** 接口返回资源不存在或访问被拒绝
- **THEN** 显示统一提示，不泄露其他应用数据

#### Scenario: 查看持久化还原结果
- **WHEN** JVM 事件为 symbolicated，当前 mapping 甚至已删除
- **THEN** 展示固定完整输出及符号表修订号，不展示重复的应用 ID、重复指纹或内部符号表 ID/SHA-256，诊断仍可查看，不实时调用还原，不显示原始堆栈切换，也不要求重新上传

#### Scenario: 补传后刷新
- **WHEN** 管理员上传 JVM mapping 后立刻返回 JVM 详情
- **THEN** 后台未完成时仍显示当前 pending/failed；刷新到成功后才显示固定结果，应用切换后旧响应不能覆盖新应用

#### Scenario: 旧详情格式被拒绝
- **WHEN** 后端响应仅有旧双份字段或使用 raw_only 状态
- **THEN** 页面报告协议不匹配，不渲染旧视图或调用实时还原补齐数据

#### Scenario: 从 JVM 事件上传准确版本
- **WHEN** 管理员从 appVersion=2.0、buildId=release 的未成功事件进入符号表页
- **THEN** 预填两个原值并选择 mapping 类型，不使用当前其他版本、最近上传记录或文件修订号代替应用版本
- **AND** 管理员可清空上传表单中的构建以登记版本默认 mapping

### Requirement: 当前代码分析修复和验证展示
报告 MUST 明示当前工作区材料与历史 APK 可能不一致，展示宿主提供的源码片段、提交时当前位置匹配结果及核验局限，明确修改与验证为宿主报告，分别显示分析结论、未修复/已修改/冲突/部分完成/失败及验证结果。分析任务 ID（`taskId`）MUST 保留单行省略展示与统一复制图标，以支持本地命令执行；结果区不再展示内部 `Run <runId>` 与源码片段 `SHA-256`。MUST 以实际回传为准，验证未执行或失败不能显示为问题已修复；文本安全转义，当前契约内的结果有界分页。页面 MUST 只支持证据版本 3 与报告版本 4，不保留旧任务、旧证据或旧报告的只读适配、自动升级或执行入口。

#### Scenario: 原始堆栈和证据不足
- **WHEN** 没有 mapping 或当前源码无法对应冻结材料中的帧
- **THEN** 显示符号或历史差异未知，允许展示当前契约的证据不足报告，不伪造完整定位，且不展示内部 Run ID 或片段 SHA-256

#### Scenario: 修改完成测试失败
- **WHEN** 报告包含已修改文件及失败或未执行的验证
- **THEN** 分开呈现两种事实，不以报告 SUCCEEDED 显示修复验证通过

#### Scenario: 不支持的分析格式
- **WHEN** 响应使用非当前证据或报告格式
- **THEN** 显示协议不匹配或资源不可用，不尝试旧版只读渲染或格式转换

### Requirement: Native Crash 事件详情展示
前端 MUST 严格解析 native_stack，展示信号、精确寄存器、模块（ELF Build ID 单行省略并支持悬浮气泡与复制图标）、主栈原始地址及逐帧当前还原结果、完整内联链、状态、源码位置和可读符号修订号；逐帧折叠的符号来源不再展示内部 `SO 文件 ID` 与 `SHA-256`。部分成功、行号缺失、采集截断与还原失败 MUST 分别表达；已成功帧后续不升级的语义 MUST 清楚。OWNER/ADMIN 可进入精确 SO 或 Java mapping 管理，不提供 JVM 分析任务入口。未知格式必须报协议错误，不实时还原或猜测结果。

#### Scenario: Native 原始详情
- **WHEN** 打开尚无成功还原单元的 Native 事件
- **THEN** native_stack 展示原信号、寄存器、模块、主辅原始帧和独立等待原因，不再笼统提示还原能力未提供，不执行实时计算

#### Scenario: 从明确模块上传 SO
- **WHEN** 管理员选择带完整 ELF Build ID 的未成功模块进入 SO 上传
- **THEN** 预填 appVersion、模块 ABI 和完整 ELF Build ID，不带应用 buildId；目标不匹配明确报错，成功只说明保存和后台工作登记，不立即显示事件已还原

#### Scenario: 模块缺少 Build ID
- **WHEN** 模块没有可靠 ELF Build ID
- **THEN** 明确该模块缺少可匹配身份，可进入该版本通用 SO 管理，但不按名称判断已匹配或声称上传即可修复此帧

#### Scenario: 应用切换及只读成员
- **WHEN** 切换应用、事件、符号类型或会话失效，或者当前角色没有写权限
- **THEN** 清理旧线程选择、预填模块、文件、冲突和迟到结果，只读成员能看已存材料但没有上传、覆盖或删除操作

#### Scenario: 函数成功但无行号
- **WHEN** 一帧已用真实 SO 取得函数名，源码行号缺失
- **THEN** 显示帧已还原和行号未知，不显示失败，并说明后续符号替换不会升级这个已固定结果

#### Scenario: 分批上传后的详情刷新
- **WHEN** 第一轮只完成部分帧，第二轮补齐其他模块或线程
- **THEN** 刷新后展示同一已发布版本的完整当前结果，旧成功帧来源修订号不变，不把两次响应拼成快照

### Requirement: Native 事件的 Java 与其他线程独立展示
Native 详情 MUST 分别展示关联 Java 栈、Java 快照及其他 Native 线程的采集和处理状态，Java 成功使用完整还原文本和可读 mapping 修订号（不展示内部 `symbolFileId` 和 `SHA-256`），未成功保留原始帧和原因。MUST 保留 Java ID、系统 TID、空栈及未知关联关系，不将主栈成功沿用到辅助线程。管理员可为未成功 Java 栈进入预填 appVersion 和原 buildId 的 mapping 管理，且可选择该版本默认 mapping。

#### Scenario: Native 已成功而 Java 等待
- **WHEN** Native 主栈全部成功但 Java 栈缺 mapping
- **THEN** 显示主栈成功及 Java 等待，提供对应 mapping 上传入口，不要求重传 SO、不显示全部线程完成

#### Scenario: Java 先完成
- **WHEN** Java 栈有 mapping 而 Native 缺 SO
- **THEN** Java 完整还原文本和修订号可读，Native 仍显示原始地址及 SO 等待，不以主栈未完成隐藏 Java 结果

#### Scenario: 同名与未知关联
- **WHEN** 多个 Native/Java 线程同名，某个已还原 Java 快照关系仍为 unknown
- **THEN** 按各自 ID 展示独立结果，关系继续未知，不把还原后的 Java 栈认作崩溃线程
