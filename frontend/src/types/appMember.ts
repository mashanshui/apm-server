import type { AppRole } from './app'
import type { UserQuery, UserStatus } from './platformUser'

/** 独立于问题跟踪的成员投影。 */
export interface AppMember {
  /** 账号标识。 */ userId: string
  /** 精确邮箱。 */ email: string
  /** 显示名称。 */ displayName: string
  /** 应用内权限。 */ role: AppRole
  /** 平台账号状态。 */ status: UserStatus
  /** 加入时间。 */ joinedAt: string
}

/** 管理列表可选角色。 */
export interface MemberQuery extends UserQuery {
  /** 空字符串表示全部角色。 */ role: AppRole | ''
}
