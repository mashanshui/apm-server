# Spec Delta: anr-monitoring-frontend

## MODIFIED Requirements

### Requirement: 查看 ANR Java 还原状态并切换原文

事件详情 MUST 分别显示主线程 Java 栈和系统 trace 的 Java 还原状态、可用的原因及可读的 mapping 修订号（不展示内部 `symbolFileId` 和 `SHA-256`）。两分区均 MUST 接入 `unified-stack-viewer` 能力：有可用还原结果（`symbolicated` 或 `partial` 且文本非空）时默认展示「还原后」，可切换「原始」；无可用还原结果时自动展示「原始」并禁用「还原后」；均采用 Crash 堆栈风格（行号、包名业务帧高亮、`APP` 标）、默认开启「自动换行」、默认未勾选「展开系统堆栈」（系统 trace 按线程分段折叠连续系统帧）且无一键复制堆栈按钮；均以纯文本安全转义渲染，系统 trace 还原视图 MUST 标明仅还原 Java 帧并保留采集片段与截断说明。

#### Scenario: 有 Java 还原结果及部分原始内容

- **WHEN** 主线程栈已经还原，系统 trace 只有部分 Java 帧还原成功，用户打开该 ANR 事件详情
- **THEN** 两分区均默认展示「还原后」视图并显示各自状态和 mapping 修订号（不展示内部符号表 ID 或 SHA-256），可分别切换至「原始」对照，trace 还原视图保留线程、锁记录和 Native 帧，并按线程分段默认折叠连续系统帧

#### Scenario: 等待 mapping、失败或不适用

- **WHEN** 分区没有匹配 mapping、还原失败或没有可处理 Java 帧
- **THEN** 页面自动展示「原始」内容并禁用「还原后」按钮，仍保留统一行号、业务帧高亮、「展开系统堆栈」折叠与默认开启的「自动换行」，有可用结果的其他分区仍默认展示「还原后」

#### Scenario: 切换 ANR 事件重置默认视图

- **WHEN** 用户在事件 A 中手动切换为「原始」视图，随后在左栏切换到已还原的事件 B
- **THEN** 事件 B 默认重新回到「还原后」视图，并恢复默认的自动换行开启与系统堆栈折叠状态
