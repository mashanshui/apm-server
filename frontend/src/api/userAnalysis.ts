/** 详情页只在内存中传递一次筛选条件。 */
export interface IdentityTarget {
  /** 所属应用。 */ appId: string
  /** 发生时间。 */ occurredAt: string
  /** 所选字段。 */ field: 'deviceId' | 'sessionId' | 'processId'
  /** 原始字段值。 */ value: string
}

/** 离开页面后不持久化任何身份。 */
let pending: IdentityTarget | undefined

/** 记录本次跳转。 */
export function prepareTarget(target?: IdentityTarget) {
  pending = target
}

/** 只消费一次且禁止跨应用使用。 */
export function takeTarget(appId: string) {
  /** 取出并立即清除。 */
  const target = pending
  pending = undefined
  return target?.appId === appId ? target : undefined
}
