/** 详情页只在内存中传递一次筛选条件。 */
export interface IdentityTarget {
  /** 所属应用。 */ appId: string
  /** 发生时间。 */ occurredAt: string
  /** 所选字段。 */ field: 'deviceId' | 'sessionId' | 'processId'
  /** 原始字段值。 */ value: string
}

/** 一次性内存时间线，只使用设备与进程交集。 */
export interface MemoryTarget {
  /** 应用边界。 */ appId: string
  /** 原事件时间。 */ occurredAt: string
  /** 安装摘要。 */ deviceId: string
  /** 进程实例。 */ processId: string
  /** 是否仅能关联接收进程。 */ historical: boolean
}

/** 离开页面后不持久化任何身份。 */
let pending: IdentityTarget | MemoryTarget | undefined

/** 记录本次跳转。 */
export function prepareTarget(target?: IdentityTarget | MemoryTarget) {
  pending = target
  // 取消旧跳转时，不清除随后发起的另一条跳转。
  return () => {
    if (pending === target) pending = undefined
  }
}

/** 只消费一次且禁止跨应用使用。 */
export function takeTarget(appId: string) {
  /** 取出并立即清除。 */
  const target = pending
  pending = undefined
  return target?.appId === appId ? target : undefined
}
