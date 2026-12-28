# anr-monitoring-frontend Spec Delta

## MODIFIED Requirements

### Requirement: 查看 ANR Java 还原状态并切换原文

事件详情 MUST 分别显示主线程 Java 栈和系统 trace 的 Java 还原状态、可用的原因及可读的 mapping 修订号（不再展示内部数据库 `symbolFileId` 和 64 位 `SHA-256`）。分区有还原结果时 MUST 可切换原文与还原视图，两者均按纯文本展示。系统 trace 的还原视图 MUST 标明还原范围是 Java 帧，并保留原有采集片段及截断说明。

#### Scenario: 有 Java 还原结果及部分原始内容

- **WHEN** 主线程栈已经还原，系统 trace 只有部分 Java 帧还原成功
- **THEN** 两分区显示各自状态和 mapping 修订号，不展示内部符号表 ID 或 SHA-256，可分别切回原文，trace 还原视图保留线程、锁记录和 Native 帧

#### Scenario: 等待 mapping、失败或不适用

- **WHEN** 分区没有匹配 mapping、还原失败或没有可处理 Java 帧
- **THEN** 页面继续显示原始内容和对应状态，有可用结果的其他分区仍可切换
