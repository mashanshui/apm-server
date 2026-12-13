# Android 运行期内存峰值上传接入

正式字段与错误见[内存指标 API](../api/memory-metrics-api.md)，身份、认证与响应校验见[接入公共规则](README.md)。采样开销见[频率实验](../../android/docs/knowledge-base/20-设备验证与采样实验.md#频率实验和默认值)，Pixel_6 模拟器与隔离服务 J1～J7 的结果见[统一验收](../validation/memory-runtime-peaks/README.md)；当前部署状态见[平台状态](../knowledge-base/00-当前实现与验证边界.md)。

## 运行边界与采集

主进程使用共享 `sessionId`/`processId` 标识一轮，SDK 有效采集期间分别累计 PSS、VSS、Java 堆最大值。前后台变化、Activity 重建及同进程 SDK 重建不分轮；关闭期间或两次采样间的瞬时尖峰不属于已覆盖范围。每项保留首次达到最大值时的时间、前后台和 Activity，读取失败保留旧值，真实 0 有效。

## 快照与下次启动补报

运行中后台原子保存完整 `current` 快照，新高及时保存，并周期保存最新有效观测截止；不追加普通样本明细，不等退出回调。快照包含固定 `eventId` 和原版本、`buildId`、身份等元数据。突然被杀只保证成功持久化部分。

下一次新进程启动先可靠封存上一轮到 `events`，再建立本轮；同进程恢复继续原轮。封存失败保留旧有效快照，不先覆盖。所有 `flush` 和网络恢复只发送已封存历史任务，不能发送当前轮。

## 确认、过期和安全

使用 v2 批量入口与 `memory_peak_summary`/`memoryPeakSummary`；`occurredAt` 等于原 `lastSampledAt`，不能改成上传时间。按[批量确认规则](README.md#批量响应与队列确认)严格核对 HTTP 200、requestId、计数和唯一错误定位，accepted/duplicate 才删除对应历史任务。可重试失败保留原内容并退避，永久错误/次数耗尽隔离。升级后的上传仍保留旧版本与旧身份。

峰值历史默认 90 天，以原 `lastSampledAt` 判断，封存和重试不续期；恰好 90 天及更早不上传。服务端窗口独立配置，客户端自定义 TTL 不自动放宽服务端限制。配额、尝试上限、清数据和卸载均可能造成无法补报；活动 `current` 不能被普通历史清理删除。旧 `memory_sample` 任务隔离，不伪造成完整运行峰值。

默认周期和可调范围见 [MemoryConfig](../../android/docs/knowledge-base/16-SDK配置指南.md#35-memoryconfig)，完整采集、比较、可靠写盘与八段各 10 分钟候选实验见[客户端测试页](../../android/docs/knowledge-base/20-设备验证与采样实验.md#运行期内存峰值验证)。模拟器结果不证明真机功耗、绘制帧因果或瞬时尖峰全覆盖。App Key 经本地配置注入，不进入样例或日志。字段示例、查询时间与统计口径统一引用 API，不在此重复维护。
