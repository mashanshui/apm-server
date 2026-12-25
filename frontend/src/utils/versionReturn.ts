import type { LocationQuery } from 'vue-router'

/** 列表、趋势和问题区允许恢复的枚举。 */
const choices: Record<string, string[]> = {
  ls: ['maxCode', 'activeDevices'], lo: ['asc', 'desc'], separate: ['1'],
  metric: ['crash', 'jvm', 'native', 'anr'], trend: ['deviceRate', 'startRate', 'coverage'],
  module: ['all', 'jvm', 'native', 'anr'],
  category: ['all', 'regression', 'new_in_window', 'resurfaced', 'worsened', 'persistent', 'insufficient', 'uncomparable'],
  tracking: ['all', 'unhandled', 'reoccurred', 'needs_verification', 'OPEN', 'IN_PROGRESS', 'RESOLVED', 'IGNORED'],
  is: ['affectedDevices', 'events', 'lastSeenAt'], io: ['asc', 'desc'],
}
/** 仅复制白名单标量，重复参数一律丢弃。 */
function selection(query: LocationQuery, prefix: string) {
  /** 只保存已提交条件，忽略详情筛选和任意路径。 */
  const result: Record<string, string> = {}
  for (const key of ['base','target','search','baseFrom','baseTo','targetFrom','targetTo','at','lp','ip','start','end',...Object.keys(choices)]) {
    /** Vue Router 已完成解码，特殊版本名不二次转义。 */
    const value = query[prefix + key]
    if (typeof value !== 'string' || !value.trim() || value.length > 256) continue
    if (choices[key] && !choices[key].includes(value)) continue
    if (['lp','ip'].includes(key) && (!/^[1-9]\d{0,2}$/.test(value) || Number(value) > 500)) continue
    if (['start','end'].includes(key) && (!/^\d{4}-\d\d-\d\d$/.test(value) || !Number.isFinite(Date.parse(value))
      || new Date(value).toISOString().slice(0,10) !== value)) continue
    if ((key.endsWith('From') || key.endsWith('To') || key === 'at') && !/^[1-9]\d{0,14}$/.test(value)) continue
    result[key] = value
  }
  /** 两个窗口必须为正且等长。 */
  const duration = Number(result.baseTo) - Number(result.baseFrom)
  if (!result.base || !result.target || result.base === result.target || !(duration > 0)
    || duration !== Number(result.targetTo) - Number(result.targetFrom)) return null
  return result
}

/** 给详情页附加独立的版本返回参数。 */
export function versionOrigin(query: LocationQuery): Record<string,string> {
  /** 已校验的比较快照。 */
  const values = selection(query, '')
  return values ? { source: 'versions', ...Object.fromEntries(Object.entries(values).map(([k,v]) => ['v_' + k,v])) } : {}
}

/** 返回目标固定为当前应用的版本分析，应用身份只取自路径。 */
export function parseVersionOrigin(query: LocationQuery, appId: string) {
  /** 不信任来源中的应用标识或重定向地址。 */
  const restored = query.source === 'versions' ? selection(query, 'v_') : null
  return restored ? { name: 'versions', params: { appId }, query: restored } : null
}
