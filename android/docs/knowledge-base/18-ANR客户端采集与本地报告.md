# ANR 客户端采集与本地报告

[返回 Android 知识库](README.md) · [宿主接入步骤](../../../docs/client-integration/anr-local-collection.md)

## 信号与采集

`performance-anr` 在主进程、API 23+ 的 arm64-v8a 进程中显式启用。原生层使用 ByteHook 1.1.1 替换 Matrix 的 xHook PLT 拦截，与项目已有 ShadowHook 2.0.0 共用运行依赖。外部 SIGQUIT 先触发 Matrix Java 采样并等待完成或超时，再准备 trace hook 并转交 ART Signal Catcher。SDK 保存 Java 栈、消息、cgroup 及判定来源。消息阈值和系统错误状态是 Matrix 的两种确认路径，`fromProcessErrorState` 用于区分两者。

PLT 代理保留 Matrix 按系统版本选择的调用方，以及首次命中同线程写入的字符串截取方式。截取结果可能只包含系统 trace 的一部分。debugger 信号分支提供主线程 Java 栈；系统 Native 转储由原处理链执行。手动 trace 在示例与测试中使用，正常宿主无需主动调用。

## 消息调度快照

启用会话后，[AnrDispatchSession](../../performance-anr/src/main/java/com/shanshui/performance/anr/AnrDispatchSession.kt) 使用 Core 的受管 Looper 订阅；相同配置的句柄共享会话，启动失败或最后一个持有者关闭时释放订阅并清空记录器。已复制快照和已保存报告不受关闭影响。挂接失败、已知覆盖断点和快照竞争分别保留受控状态，不影响原 ANR 判定。

[AnrDispatchRecorder](../../performance-anr/src/main/java/com/shanshui/performance/anr/AnrDispatchRecorder.kt) 使用单调时钟测量消息，已完成消息读取主线程 CPU 毫秒：超过 200 ms 的消息单独记录，其余消息按实际执行耗时累计到 300 ms 结算；可连续观察的间隔超过 100 ms 时另记间隔。组的跨度包含短间隔，Wall Time 只累计消息执行时间；CPU 读取失败保持缺省。历史按采样前 30 秒及最多 100 条限制，未结算组计入历史，执行中消息单独保留。

外部 SIGQUIT 的早期 Java 采样线程在读取主线程栈前尝试复制同次快照；竞争时立即返回不可用，后续确认和延迟轮询沿用原 `captureId` 与快照，不在主线程恢复后补拍。确认报告在后台清理标识并按实际 JSON 字节控制分区预算，冻结后沿用原队列和身份重试。相对时间、状态、字段和接收限制统一见 [ANR API](../../../docs/api/anr-api.md#消息调度分区)。

## 本地报告和生命周期

`AnrComponent` 将采集回调异步写入应用私有 `noBackupFilesDir/performance-anr`。每次外部信号捕获具有独立标识，判定和可证实归属的 trace 使用同次标识；无法区分的 trace 标为不可用。报告保留当次会话和进程身份，重启后可以按 ID 读回。SDK 按配置对已登记报告执行数量、容量和过期清理。采集关闭或平台不支持时仍可通过报告入口读取原数据。全量 SDK 复用运行身份，借用组件或传输会话时只释放自身资源；旧 Native 回调尚未结束时同进程重新启动会返回 `matrix_restart_busy`。

## 冻结与上传

只有 Matrix 判定为 `SIGNAL_ANR` 且显式启用上传时才建立待上传事件。核心先落盘，随后在有限窗口内补充可关联的 `ANR_INFO`、trace、内存、Logcat、FD、进程和设备信息；中断时保留已提交材料并标记未完成分区，不采集新进程现场冒充旧现场。冻结载荷按原目标及原身份重试，手动 trace 和历史纯本地报告不回灌。采集与上传开关、接入和确认语义见[客户端接入](../../../docs/client-integration/anr-local-collection.md)，字段与大小限制见 [ANR API](../../../docs/api/anr-api.md)。

源码入口：[AnrComponent](../../performance-anr/src/main/java/com/shanshui/performance/anr/AnrComponent.kt)、[AnrReportStore](../../performance-anr/src/main/java/com/shanshui/performance/anr/AnrReportStore.kt)、[MatrixTracer](../../performance-anr/src/main/cpp/MatrixTracer.cc)。

## 验证与限制

- Pixel 4 XL / API 33 真机已观察到系统输入 ANR、主线程锁环和本地报告。华为 API 29 真机可以处理受控外部 SIGQUIT；厂商无响应提示时是否向目标进程发送 SIGQUIT 尚未证实。两台真机已验证 debugger 信号的 Java 栈采集，系统 Native 转储是否完成仍未确认。
- 旧版系统分支按实际镜像留证，API 23/24/26 模拟器的系统 trace 文件需预置。华为 API 29 的 32 位进程验证了采集降级和历史报告读取。
- 正常宿主不主动请求手动 trace。重叠或迟到的写入无法可靠区分时不会关联可疑 trace；缺失写入导致未消化计数持续存在时，后续 trace 仍可能无法关联，核心 ANR 采集不受此限制。
- Android 15/API 35 arm64 模拟器验证了两类系统输入 ANR、本地报告与隔离后端详情的一致性及真实断网重启补传；调度记录的目标真机、其他 ROM 和长期性能仍待验证。高密度负载的 CPU、进程级分配和 PSS 结果及其限制见[本次验收记录](../../../openspec/changes/archive/2026-11-28-add-anr-dispatch-timeline/verification/验收记录.md)。
- 已验证权限类写入失败及归档任务尚在队列时进程被终止的恢复。进程在正文落盘、索引提交前被终止时，未登记正文可能残留并超出索引清理范围。该窗口、采集中关闭和实际磁盘耗尽待验证。

旧版本地采集证据见 [场景对应表](../../../openspec/changes/archive/2026-11-21-add-android-anr-collection/scenario-matrix.md) 和 [验证记录](../../../openspec/changes/archive/2026-11-21-add-android-anr-collection/verification.md)；当前上传、模拟器系统输入 ANR、补传与 Release mapping 证据见[跨端验收](../../../openspec/changes/archive/2026-11-25-add-android-anr-reporting/device-validation.md)。模拟器结果不能外推到其他系统或物理设备。
