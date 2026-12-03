## MODIFIED Requirements

### Requirement: 现有事件详情展示与复制

Crash、卡顿、ANR 事件及内存报告的详情 API MUST 回传 `processId`，页面 MUST 分别展示“设备 ID”“启动 ID”“进程 ID”，每个有值字段 MUST 支持复制完整原值；已有进程名称 MUST 继续展示并标为“进程名”。空值 MUST 展示统一占位且不提供有效复制动作。复制失败 MUST 提供失败反馈，MUST NOT 显示成功。系统 MUST NOT 新增身份关联查询接口、身份关联列表、身份关联路由或 ID 跳转。

#### Scenario: 查看和复制完整身份
- **WHEN** 用户打开有完整身份的 Crash、卡顿、ANR 或内存报告详情并复制某个 ID
- **THEN** 页面复制该字段完整值并反馈成功，页面不跳转

#### Scenario: 缺失身份与复制失败
- **WHEN** 事件字段缺失或浏览器拒绝剪贴板写入
- **THEN** 缺失字段显示占位，写入失败显示失败反馈，不复制占位内容或误报成功

#### Scenario: 保持应用权限边界
- **WHEN** 用户没有对应应用事件的访问权限
- **THEN** 现有鉴权阻止详情访问，新增身份字段不绕过应用隔离
