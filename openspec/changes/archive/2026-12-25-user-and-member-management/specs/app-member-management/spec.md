# app-member-management Specification

## Purpose

为 Android APM 平台提供按应用隔离的成员管理接口与独立管理页面，使应用成员能够查看当前应用的协作成员及其邮箱和账号状态，并使应用 `OWNER` 与 `ADMIN` 能够在严格的角色层级和安全护栏下按精确邮箱添加成员、调整角色及移除成员。

## ADDED Requirements

### Requirement: 应用成员可分页查看当前应用的成员列表

系统 MUST 允许当前应用的任意角色成员（`OWNER`、`ADMIN`、`DEVELOPER`、`VIEWER`）分页查看该应用的成员列表，并支持按邮箱或显示名称关键词、应用角色及账号状态（`ACTIVE` / `DISABLED`）在数据库侧过滤与分页（默认单页 20 条，最大 100 条）。返回条目 MUST 包含成员用户标识、规范化邮箱、显示名称、应用角色、账号状态与加入时间，列表响应 MUST 设置 `Cache-Control: no-store`。对无成员关系的已登录用户，系统 MUST 返回 `404 APP_NOT_FOUND`。

#### Scenario: 普通成员查看应用成员列表

- **WHEN** 应用的 `VIEWER` 或 `DEVELOPER` 查询当前应用的成员管理列表
- **THEN** 系统返回包含成员邮箱、显示名称、角色、账号状态（含已停用成员）和加入时间的分页结果，且响应头包含 `Cache-Control: no-store`

#### Scenario: 非成员尝试访问应用成员列表

- **WHEN** 不属于目标应用的已登录用户请求该应用的成员管理列表
- **THEN** 系统返回 `404 APP_NOT_FOUND` 且不泄露应用或成员信息

#### Scenario: 问题跟踪保持原有活跃可指派成员语义

- **WHEN** 前端问题跟踪面板请求当前应用的活跃可指派成员列表
- **THEN** 系统继续仅返回 `ACTIVE` 成员的有界轻量列表及 `assignable` 标记，不受成员管理页包含 `DISABLED` 成员或分页结构的影响

### Requirement: 按精确邮箱向应用添加活跃成员

系统 MUST 仅允许应用 `OWNER` 与 `ADMIN` 通过精确邮箱（去除首尾空白并转小写）向当前应用添加平台用户，且 MUST NOT 提供枚举或模糊搜索全平台用户的接口。目标邮箱对应的账号 MUST 存在且状态为 `ACTIVE`；目标账号不存在时返回 `404 USER_NOT_FOUND`，目标账号为 `DISABLED` 时返回 `409 USER_DISABLED`，已是当前应用成员时返回 `409 APP_MEMBER_CONFLICT`。`OWNER` 可分配任意角色，`ADMIN` 只能分配 `DEVELOPER` 或 `VIEWER`；`DEVELOPER`、`VIEWER` 发起请求或 `ADMIN` 分配 `OWNER`/`ADMIN` 时 MUST 返回 `403 FORBIDDEN`。

#### Scenario: Owner 按精确邮箱添加 Admin 成员

- **WHEN** 应用 `OWNER` 提交一个活跃平台用户的精确邮箱并指定角色 `ADMIN`
- **THEN** 系统返回 `201` 与新成员详情，该用户随后即可访问该应用

#### Scenario: Admin 尝试添加 Owner 或 Admin 成员

- **WHEN** 应用 `ADMIN` 提交活跃用户邮箱并指定角色为 `ADMIN` 或 `OWNER`
- **THEN** 系统返回 `403 FORBIDDEN` 且不写入成员记录

#### Scenario: 添加已停用或不存在的邮箱

- **WHEN** 应用 `OWNER` 提交不存在的邮箱或已停用账号的邮箱
- **THEN** 系统分别返回 `404 USER_NOT_FOUND` 或 `409 USER_DISABLED`，不写入成员记录

#### Scenario: 重复添加已有成员

- **WHEN** 应用 `OWNER` 或 `ADMIN` 提交当前应用已有成员的邮箱
- **THEN** 系统返回 `409 APP_MEMBER_CONFLICT`，不改变该成员原有角色

### Requirement: 按角色层级修改成员角色并保护最后一名活跃 Owner

系统 MUST 仅允许应用 `OWNER` 与 `ADMIN` 修改当前应用其他成员的角色，并禁止任何角色修改自身的角色（返回 `409 SELF_MEMBER_OPERATION_NOT_ALLOWED`）。`OWNER` 可将其他成员修改为任意合法角色；`ADMIN` 仅可将当前角色为 `DEVELOPER` 或 `VIEWER` 的成员调整为 `DEVELOPER` 或 `VIEWER`，对 `OWNER`/`ADMIN` 成员发起修改或尝试赋予 `ADMIN`/`OWNER` 角色 MUST 返回 `403 FORBIDDEN`。系统 MUST 在应用级并发锁保护下确保操作后该应用仍至少保留 1 名 `ACTIVE` 状态的 `OWNER`，否则返回 `409 LAST_ACTIVE_OWNER_REQUIRED`。

#### Scenario: Admin 在 Developer 与 Viewer 之间调整角色

- **WHEN** 应用 `ADMIN` 将一名 `VIEWER` 成员的角色修改为 `DEVELOPER`
- **THEN** 系统保存新角色并返回更新后的成员信息

#### Scenario: Admin 尝试修改其他 Admin 或 Owner 的角色

- **WHEN** 应用 `ADMIN` 尝试修改目标角色为 `ADMIN` 或 `OWNER` 的成员
- **THEN** 系统返回 `403 FORBIDDEN` 且目标成员角色保持不变

#### Scenario: 尝试修改自身角色

- **WHEN** 应用 `OWNER` 或 `ADMIN` 对自身用户标识发起修改角色请求
- **THEN** 系统返回 `409 SELF_MEMBER_OPERATION_NOT_ALLOWED` 且自身角色保持不变

#### Scenario: 降级后不再存在活跃 Owner

- **WHEN** 某应用仅有 1 名 `ACTIVE` 状态的 `OWNER`（其余 `OWNER` 均为 `DISABLED` 或不存在）且有操作试图将其降级
- **THEN** 系统拒绝变更并返回 `409 LAST_ACTIVE_OWNER_REQUIRED`

### Requirement: 按角色层级移除成员并立即撤销应用访问权

系统 MUST 仅允许应用 `OWNER` 与 `ADMIN` 移除当前应用的其他成员，禁止任何角色移除自身（返回 `409 SELF_MEMBER_OPERATION_NOT_ALLOWED`）。`OWNER` 可移除任意其他成员（含已停用成员），但 MUST 在应用级并发锁保护下确保移除后仍至少保留 1 名 `ACTIVE` 状态的 `OWNER`（否则返回 `409 LAST_ACTIVE_OWNER_REQUIRED`）。`ADMIN` 仅可移除角色为 `DEVELOPER` 或 `VIEWER` 的成员，尝试移除 `OWNER` 或 `ADMIN` MUST 返回 `403 FORBIDDEN`。移除成功后，被移除用户后续访问该应用任一接口 MUST 立即返回 `404 APP_NOT_FOUND`。

#### Scenario: Owner 移除已停用的旧成员

- **WHEN** 应用 `OWNER` 移除一名状态为 `DISABLED` 的普通成员
- **THEN** 系统删除该成员记录并返回 `204`，成员列表中不再出现该成员

#### Scenario: Admin 尝试移除其他 Admin

- **WHEN** 应用 `ADMIN` 发起移除同应用另一名 `ADMIN` 成员的请求
- **THEN** 系统返回 `403 FORBIDDEN` 且不删除成员记录

#### Scenario: 被移除成员后续访问原应用

- **WHEN** 成员被移出当前应用后，其原会话再次请求该应用的数据或成员接口
- **THEN** 系统立即返回 `404 APP_NOT_FOUND`

### Requirement: 应用成员管理独立页面呈现角色受控的操作

控制台 MUST 在 `/apps/:appId/members` 提供应用成员管理独立页面。所有应用成员打开该页时 MUST 能查看分页成员列表、搜索筛选、成员邮箱、角色标签与账号状态（含已停用徽标）。`OWNER` 与 `ADMIN` MUST 可见“添加成员”表单以及受角色层级约束的行内角色切换与移除按钮（自身行和超出权限层级的行 MUST 禁用或隐藏写操作，移除前 MUST 二次确认）；`DEVELOPER` 与 `VIEWER` MUST 显示只读说明且不渲染写操作控件。

#### Scenario: Owner 在成员管理页管理成员

- **WHEN** 应用 `OWNER` 打开 `/apps/:appId/members`
- **THEN** 页面展示成员邮箱、角色与状态，允许输入精确邮箱添加任意角色成员，并对除自身外的成员提供角色修改与移除确认操作

#### Scenario: Admin 打开成员管理页

- **WHEN** 应用 `ADMIN` 打开 `/apps/:appId/members`
- **THEN** 添加成员的角色选择器仅提供 `DEVELOPER` 与 `VIEWER`，`OWNER` 和其他 `ADMIN` 行不提供修改或移除操作

#### Scenario: Viewer 打开成员管理页

- **WHEN** 应用 `VIEWER` 打开 `/apps/:appId/members`
- **THEN** 页面只读展示包含成员邮箱与状态的列表，不显示添加表单或行内编辑、移除控件
