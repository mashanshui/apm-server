/** 服务端允许的处理状态。 */
export type IssueStatus = 'OPEN' | 'IN_PROGRESS' | 'RESOLVED' | 'IGNORED'

/** 正式问题身份，事件标识不参与。 */
export interface IssueKey {
  /** 应用。 */ appId: string
  /** 模块。 */ module: 'jvm' | 'anr'
  /** 归组算法。 */ fingerprintVersion: 'resolved-v1' | 'anr-v1'
  /** 正式指纹。 */ fingerprint: string
}

/** 应用内可见的操作人。 */
export interface Actor {
  /** 稳定用户标识。 */ userId: string
  /** 已离开应用时可能为空。 */ displayName: string | null
}

/** 有界成员候选。 */
export interface IssueMember extends Actor {
  /** 当前角色。 */ role: string
  /** 是否允许指派。 */ assignable: boolean
}

/** 可编辑的公共字段。 */
interface Fields {
  /** 当前状态。 */ status: IssueStatus
  /** 预计或实际版本。 */ fixedAppVersion: string | null
  /** Android 版本码。 */ fixedVersionCode: number | null
  /** 构建标识。 */ fixedBuildId: string | null
  /** 处理备注。 */ note: string | null
}

/** 全量写入表单。 */
export interface IssueUpdate extends Fields {
  /** 读取时的版本。 */ expectedVersion: number
  /** 负责人。 */ assigneeUserId: string | null
}

/** 变更前后快照。 */
export interface IssueSnapshot extends Omit<IssueUpdate, 'expectedVersion'> {
  /** 本次解决时间。 */ resolvedAt: string | null
}

/** 服务端返回的当前记录与历史。 */
export interface IssueTracking extends Fields, Omit<IssueKey, 'appId'> {
  /** 是否已落库。 */ tracked: boolean
  /** 当前版本。 */ version: number
  /** 负责人及当前成员状态。 */ assignee: (Actor & { active: boolean; member: boolean }) | null
  /** 解决时间。 */ resolvedAt: string | null
  /** 最后操作时间。 */ updatedAt: string | null
  /** 最后操作人。 */ updatedBy: Actor | null
  /** 历史总条数。 */ historyTotal: number
  /** 最近五十条变更。 */ history: Array<{
    id: number; action: 'CREATED' | 'UPDATED'; createdAt: string; actor: Actor
    before: IssueSnapshot | null; after: IssueSnapshot
  }>
}
