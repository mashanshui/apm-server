/** 平台账号的可用性。 */
export type UserStatus = 'ACTIVE' | 'DISABLED'

/** 查询只返回公开字段。 */
export interface PlatformUser {
  /** 账号标识。 */ id: string
  /** 登录邮箱。 */ email: string
  /** 显示名称。 */ displayName: string
  /** 当前状态。 */ status: UserStatus
  /** 平台管理员标志。 */ platformAdmin: boolean
  /** 创建时间。 */ createdAt: string
  /** 最近修改时间。 */ updatedAt: string
}

/** 两种管理列表共用的分页响应。 */
export interface ManagementPage<T> {
  /** 当前页。 */ items: T[]
  /** 从一开始。 */ page: number
  /** 每页条数。 */ size: number
  /** 匹配总数。 */ totalItems: number
  /** 总页数。 */ totalPages: number
}

/** 查询参数。 */
export interface UserQuery {
  /** 搜索词。 */ query: string
  /** 空字符串表示全部状态。 */ status: UserStatus | ''
  /** 页码。 */ page: number
}
