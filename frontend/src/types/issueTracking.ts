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

/** 对比页和详情页共用的负责人展示信息。 */
export interface IssueAssignee extends Actor {
  /** 账号是否可用。 */ active: boolean
  /** 是否仍在应用内。 */ member: boolean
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

/** 详情与版本对比共用的核验标签。 */
export const fixLabels = {
  NOT_APPLICABLE: '不适用', NO_REOCCURRENCE: '窗口内未见再现', NEEDS_VERIFICATION: '修复待核实',
  REOCCURRED: '修复后再现', UNAVAILABLE: '核验暂不可用',
}
/** 服务端证据的中文说明。 */
export const fixReasons = {
  HIGHER_VERSION_CODE: '更高版本码再次命中', MATCHED_FIX_BUILD: '修复构建再次命中',
  MATCHED_FIX_VERSION_CODE: '修复版本码再次命中', MISSING_FIX_VERSION_CODE: '未填写修复版本码',
  INVALID_EVENT_VERSION_CODE: '上报版本码无效', OCCURRED_BEFORE_RESOLVED: '事件发生在解决之前',
  DIFFERENT_BUILD_SAME_VERSION_CODE: '版本码相同，构建不同', STORE_UNAVAILABLE: '分析存储不可用，人工状态不受影响',
}
/** 仅返回最高优先级证据的统计和最新样本。 */
export interface FixVerification {
  /** 独立于人工状态的结论。 */ status: keyof typeof fixLabels
  /** 判定依据。 */ reasons: Array<keyof typeof fixReasons>
  /** 命中规模。 */ matchedEvents: number; affectedDevices: number; ignoredOlderEvents: number
  /** 命中时间。 */ firstMatchedAt: string | null; lastMatchedAt: string | null
  /** 实际核验范围。 */ windowFrom: string | null; windowTo: string | null
  /** 最近一条命中。 */ sample: {
    eventId: string; appVersion: string; versionCode: number | null; buildId: string; occurredAt: string
  } | null
}

/** 服务端返回的当前记录与历史。 */
export interface IssueTracking extends Fields, Omit<IssueKey, 'appId'> {
  /** 当前查询的核验结果。 */ fixVerification: FixVerification
  /** 是否已落库。 */ tracked: boolean
  /** 当前版本。 */ version: number
  /** 详情独立解析当前负责人的指派权限，不受候选列表上限影响。 */ assignee: (IssueAssignee & { assignable: boolean }) | null
  /** 解决时间。 */ resolvedAt: string | null
  /** 最后操作时间。 */ updatedAt: string | null
  /** 最后操作人。 */ updatedBy: Actor | null
  /** 历史总条数。 */ historyTotal: number
  /** 最近五十条变更。 */ history: Array<{
    id: number; action: 'CREATED' | 'UPDATED'; createdAt: string; actor: Actor
    before: IssueSnapshot | null; after: IssueSnapshot
  }>
}
