# 后端符号表实现

## 模块与当前范围

`symbol.api` 提供元数据、固定文件租约、版本选择器及安全错误；数据库、文件卷、R8、ZIP、ELF 及受限构建上传控制器（`BuildSymbolUploadController`）实现在 `symbol.internal`。Crash/Jank 只使用公开边界。工作树已接入版本默认/构建专用 mapping、版本后台任务、SO 批次，以及基于 `X-App-Key` 的受限构建自动上传与 `WEB`/`BUILD_PLUGIN` 上传来源审计；本地既有服务及云端不随源码自动更新，环境状态以[平台状态](../../../docs/knowledge-base/00-当前实现与验证边界.md)为准。完整协议和客户端步骤分别归[符号表 API](../../../docs/api/symbol-api.md)、[接入说明](../../../docs/client-integration/symbol-mapping.md)。

上报事件保留必填原 buildId；网页 mapping 登记可空表示该版本默认范围，而构建自动上传 mapping 强制要求非空 buildId 且禁止写入版本默认。SO 不使用应用 buildId，工作树支持后台 Native 地址还原。SDK/processor 固定 1.0.4，不改外部 btrace。

## 元数据、文件与事务

活动身份分别为 `(appId,appVersion,NULL)` 默认 mapping、`(appId,appVersion,buildId)` 专用 mapping，以及 `(appId,appVersion,abi,elfBuildId)` SO。V17 的局部唯一索引分别约束这些身份，旧无版本 mapping 独立保留原构建、文件和审计，不参与新版选择、对账或进度。V19 增加类型/版本/更新时间/symbolId 的活动分页索引，列表的全部过滤和键集排序在数据库执行；游标绑定完整筛选，包括旧无版本标记。`unversioned=true` 同时限制版本为空和类型为 MAPPING。

`SymbolVersionQueryRepository` 先按应用、活动状态及可选精确版本限定有版本记录，再按版本分组。类型及 ABI 用 `HAVING BOOL_OR(...)` 判断，保留同版本所有文件参与统计。按 `MAX(updated_at) DESC, app_version DESC` 翻页，游标记录微秒时间与版本并绑定应用和筛选。数据库最多返回页大小加一行。旧无版本记录数按应用另查，不受版本筛选影响。

V24 的 `app_symbol_file_version_summary_idx` 以应用、版本、更新时间为键，包含类型、构建和 ABI。另一索引 `app_symbol_file_legacy_unversioned_idx` 只收录活动旧记录。分页限制返回量，聚合仍可能扫描当前应用的全部活动版本记录。合成数据与执行计划见[性能边界](06-测试与质量保障.md#符号表端到端与性能边界)。

mapping 先同卷暂存、计算实际大小和 SHA-256，再调用官方 R8 校验。不可覆盖 UUID 键发布后，在短事务中写元数据、审计和版本唤醒。网页上传与构建插件上传共用同一核心校验与幂等链路（`SymbolManagementService.uploadFromBuildPlugin` 强制非空 `buildId`、`uploadSource = BUILD_PLUGIN`、`uploadedBy = null`）：同内容幂等确认不增修订，不同内容返回 `409`（构建入口禁止覆盖，网页入口要求修订条件确认）。替换和删除仅由网页管理员执行（`SymbolFileEntity.replace` 将 `uploadSource` 切换为 `WEB` 并记录真实 `uploadedBy`，审计落库 `actor_source = WEB` 与 `changed_by`），历史身份软删除，重传创建新 symbolId。文件到最后一个在途租约退出才回收；专用存在但不可读时禁止回退默认。

SO 的 `NativeBatchWriter` 在同一版本的数据库事务锁内，按稳定顺序锁定所有已存在模块，并校验包括“预期不存在”项的完整快照；唯一索引兜底新建竞争。构建入口（`NativeBatchService.uploadFromBuildPlugin` / `NativeBatchWriter.commitFromBuildPlugin`）传入空确认快照并标记 `BUILD_PLUGIN` 来源且不写操作用户，仅新建或同内容幂等，任意已有模块内容不同即整批回滚并返回 `409 SYMBOL_BATCH_CONFLICT`。全部条件通过才写元数据和审计，同摘要不增加修订；任何冲突整批回滚。SO 和旧无版本记录的删除不唤醒 JVM。已确认回滚可回收新文件；提交确认未知保留所有可能已引用文件，普通原批次重传用于对账。启动清理逐文件核对活动引用，清理受控上传暂存及中断归档目录，数据库不可用时不猜测引用。

文件租约是单实例进程内计数，登记、释放与文件退休回收串行，不提供多实例共享卷协调。原 ZIP 不长期保存，不执行或加载 SO，不使用客户端归档路径作为存储路径。

内部 SO 读取入口按应用、版本、ABI 和完整 ELF Build ID 精确选择，并在活动行锁内固定修订；文件不可读返回存储故障，替换或删除不会回收仍有租约的旧文件。该入口本身不启动 Native 地址还原。

工作区的符号模块还提供基于固定租约的内部 Native 批量地址解析接口，返回无编译机路径的函数、内联链和源码位置；该接口不接收调用方文件路径。独立批处理组件已覆盖主辅线程按精确身份合并地址、保留首次成功及临时失败退避，并以合成夹具和真实 ELF 测试；Crash 后台已接入此组件，上传 SO 仍不代表事件已完成还原。

Native 内关联 Java 栈和 Java 线程快照的独立批处理组件复用版本 mapping 选择与完整 R8 输出；每条栈独立固定成功来源，不可读来源保留原栈并退避。组件测试和隔离真实后端联合验收覆盖独立栈、不可读来源及查询链路，具体验证与限制见[联合验收](../../../docs/validation/native-symbolication/README.md)。

工作区已接入后台的 Native 批量调用、工具子进程执行器与 JSON 解析器：批量调用对固定 SO 的地址规范化和去重，执行器采用单许可、并发读取、输出预算和超时回收，版本探测仅接受 19.1.7；JSON 解析器保留物理地址及内联顺序并移除源码目录。每模块输入和标准输出各有 512 KiB 上限，标准错误 16 KiB，单帧最多 32 个内联项和 16 KiB 工具 JSON；无真实函数名不记成功。Landlock 不可用与工具不可用分别返回安全失败，既不记录标准错误原文，也不实时回退执行。受控进程的超时、并发许可和退出回收已有自动化覆盖，隔离双库和真实 ELF/HTTP 测试已覆盖后台链路；真实设备与生产环境仍待验收。

Native 事件每轮新增的主辅物理帧还原结果合计最多 512 KiB，按各帧完整结果（含内联链与来源）的 UTF-8 JSON 字节计算；即使多个帧共享一个去重地址，也按实际保存的每个物理帧计数。关联 Java 栈与其他 Java 线程每轮新增的完整还原文本合计最多 256 KiB，单栈仍限 32 KiB。已固定的旧成功结果不占用新一轮预算；累计超限的单元保留原始内容、记录失败和实际尝试来源，并在至少 30 秒后允许同一来源重试，不截断结果。

## 版本后台与公平推进

`CrashSymbolicationJobs` 按应用和版本合并通知，独立维护 wake/claim/lease 代次和稳定 jobId。所有结果门禁核对 jobId、版本、owner、代次及数据库当前租约时间，重建任务不能被旧租约命中。执行期间到达的通知不会被释放吞掉，普通唤醒不重置扫描位置。

工作树已按 JVM/Native 类型隔离版本任务、租约、通知代次和进度；领取通过管理库事务门禁保证全局最多一个有效版本租约。Native 的发布次数与失败单元次数独立于 JVM 计数；SO 批次及版本化 mapping 同事务登记 Native 工作，接收通知失败由活动来源对账补偿。Native 后台已接入有界候选扫描与调度，真实设备和生产环境验收仍待完成。

版本没有任何活动 mapping 时直接等待，不扫描遥测。否则先在 ClickHouse 限定应用、版本、30 天窗口、JVM 类型及 FINAL 最新 pending/failed 状态，读取最多 100 个轻量身份与来源；第一阶段不读取堆栈或诊断。按有限构建选择专用/默认并固定文件租约，仅为适用来源读取载荷。第二阶段使用已确定的 `(buildId,eventTime,eventId)` 联合定位，不能只凭 eventId 扩大读取。遇到响应预算失败逐次减半，单条仍超预算保留材料、延期并推进轮转，不提高查询预算。

无匹配、同来源确定性失败和未到 retryAt 的事件安全跳过。完成子批后仅推进连续完成的候选前缀，期限耗尽仍可从安全位置继续；空页回到开头，后续轮转发现更早的迟到事件。文件不可读不挡住其他有限子批，存储及资源失败退避，不作为全部成功。每进程同时一个版本，一次扫描最多 100 身份，所有子批共享开始新工作的 30 秒期限；单次 R8 调用不能承诺被强制中断。

失败重试比较实际 symbolId/revision。默认替换、专用新增/删除引起实际来源变化时可重试，其他构建不受错误专用文件影响。首次成功先在 PostgreSQL publication 固定完整字节、来源和状态序列，再向 ClickHouse 重放并读回确认；恢复优先重放原字节，禁止重新计算。已成功事件始终排除。主异常成功后辅助线程使用相同文件的独立保活租约，单线程最多等待 2 秒、输出 32 KiB，辅助输出合计 256 KiB；失败保留原始帧，不参与主异常指纹，随主异常固定。单份 publication 上限 4 MiB，总未确认默认 100 条/16 MiB。

`SymbolVersionService` 从 `CrashSymbolicationWork` 分别读取同应用版本的 JVM 和 Native 任务进度，一次返回两组结果。只读 PostgreSQL，不查询遥测总量，也不要求某个文件仍然活动。默认和专用 mapping 共享 JVM 本轮计数，同版本 SO 共享 Native 本轮状态发布和失败单元计数；旧无版本登记不参与进度查询。Native 原始接收为 raw_native/pending，后台可发布保留原始现场的 native_stack；Native 地址使用 SO，其关联 Java 栈独立使用 mapping，不进入 JVM 主异常发布路径。

## Jank 1.0.4

对同一不可变 v3 ZIP 有界预检包名、版本和非空构建；processor 完整性校验后的 resolver 回调核对包名/构建，以预检版本调用统一选择器，最终报告再次核对身份。解析期间固定文件租约，既存证据及重复事件不回算。无登记允许未解混淆解析，查询或固定文件故障返回可重试错误。无需升级 1.0.4 回调格式。

## SO 接收与校验

网页路由的 Session/角色和请求头 CSRF、以及构建路由 `POST /ingest/v1/symbols/native-batches` 的 `X-App-Key` 认证均先于正文读取。`NativeUploadFilter` 同步拦截两条 SO 批次路由，在 DispatcherServlet multipart 之前完成鉴权并取得单实例、不排队许可，检查同卷至少 768 MiB 余量；许可覆盖接收、归档、提交和清理。复用容器的流式 multipart 解析器（按路由分别使用 `NativeMultipartBody.WEB_FIELDS` 与 `BUILD_PLUGIN_FIELDS` 严格限制允许字段），将请求转换为 Spring multipart 请求，避免默认解析先缓存大包。总期限 60 秒，每次底层读取前后检查，单次阻塞由真实 Tomcat Connector（`NativeServletConfiguration` 匹配以 `/symbols/native-batches` 结尾的 `POST` 请求）的 60 秒上传读取超时及 Nginx 无缓冲代理保护。提前拒绝后禁用容器对剩余 SO 正文的吞读，数据库语句和锁等待使用当前剩余期限。提前拒绝使用明确长度的标准 JSON 响应，避免断开的上传连接造成客户端误判截断响应。

归档内容校验使用明确的 ZIP 格式异常，ELF 越界使用 ELF 内容异常；超时和中断使用独立的 `InterruptedIOException`，其他磁盘 I/O 按存储不可用处理。ZIP 库会包装索引读取异常，因此其输入通道在底层 I/O 边界先保留存储故障身份，避免合法文件被误报为非法归档；不增加压缩体内存副本。正文接收后阶段也使用可重试 503，内容错误维持 422、字节超限维持 413。数据库提交后若暂存清理失败，保留已引用的发布键，普通重传对账不增加修订或审计。

压缩 ZIP 256 MiB、请求 260 MiB、SO 单文件 128 MiB、实际解压总量 512 MiB；中央目录 1 MiB、归档条目 256、去重后的模块身份 128、路径深度 8、UTF-8 路径 1024 字节。文本 part 64 KiB、part 头 8 KiB。控制卷仅保留一份压缩体和一组解压材料，摘要在原暂存 SO 上计算，发布使用同卷移动，不复制额外整包。目录、明确辅助文件也计入实际解压预算。

Commons Compress 1.28.0 只提供 ZIP 元数据读取，先检查中央目录预算，再逐条验证本地头、类型、路径、CRC 及实际解压量；候选支持 `.so`、`.so.sym`、`.so.dbg`，可直接接收 AGP `native-debug-symbols.zip`。拒绝加密、多卷、ZIP64、链接、穿越、特殊文件、重复路径和嵌套归档。任一错误整批不发布。只读 ELF 检查支持四 ABI 小端 ET_DYN，所有偏移、表、字符串及 note 检查溢出和预算，提取完整 1～64 字节 GNU Build ID，检查已定义函数符号及调试段存在性。只有 dynsym 不接受，不解释 DWARF 或保证每帧还原。后缀与目录不决定身份；原文件名用于显示，逐候选在去重前验证文件名最多 255 个 Unicode 码点，超长以 422 拒绝整批，不截断。服务端生成的键用于存储。

Spring/云端 Compose 默认单文件 256MB、请求 260MB；mapping 自身仍执行 32 MiB 业务限制。Nginx 的 SO 子路由关闭请求缓冲，读取/发送 60 秒、响应等待 75 秒；总入口 260m。共享内存报告继续执行自己的 metadata/report/HPROF 预算，不因此放宽其业务校验。

## 升级与恢复

1. 正式切换前备份同一时点的 PostgreSQL 与符号卷，暂停接收和符号写入，排空未确认 publication，停止旧后端并等待租约释放或过期。
2. V17/V18 守卫遇到有效租约或未确认发布明确失败；不得删除载荷、成功来源或重置状态序列来绕过。V18 在原任务表增加稳定 jobId 主键、可空版本和扫描游标，旧构建行保留计数与身份，退役为 waiting_mapping/legacy_unversioned 并退出领取；新版本行 buildId=null，以局部唯一索引合并。已确认旧 publication 保持空版本及原来源，新未确认发布必须带版本。
3. 协调后端、网页和 multipart 配置发布，明确版本重新上传旧登记，核对默认/专用、SO 版本进度、Native 原始材料及还原结果。SDK、队列与遥测无需迁移或清空。
4. 回退须停新进程，按同一备份点恢复管理库、文件卷和匹配的应用版本；新写入后不能只回退二进制。ClickHouse 成功结果不能改回旧原始状态，跨库无损恢复需另行演练，当前不作保证。

真实 PostgreSQL 的迁移、NULL 唯一性、来源选择、审计及提交确认丢失测试和真实 Servlet 的 256 MiB 边界属于隔离自动化证据，不代表已部署或生产容量。查询规模与复现见[性能基线](crash-query-performance-baseline.md)，完整测试入口见[测试保障](06-测试与质量保障.md)。
