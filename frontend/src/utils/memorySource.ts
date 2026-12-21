import type { LocationQuery } from 'vue-router'

/** 只保存已知列表字段，不接受返回 URL、嵌套来源或新增身份。 */
const keys = ['from','to','appVersion','deviceModel','processName','scene','manufacturer','sdkInt','dumpReason',
  'signature','keyword','page','pageSize','sort','order','interval','trendMetric','metric','issueSignature',
  'fromReportList','reportPage','eventId','originEventId','source']
/** 限定为路由白名单中的单个字符串。 */
function pick(query: LocationQuery) {
  return Object.fromEntries(Object.entries(query).filter(([key,value]) => keys.includes(key) && typeof value === 'string'))
}
/** 只为详情与原列表设备条件不同的情况暂存来源，切应用时清空。 */
const sources = new Map<string, { appId: string; device: string }>()

/** 应用切换、退出登录后不可复用之前的设备筛选。 */
export function clearMemorySources() {
  sources.clear()
}

/** 仅接受列表中已有的合法设备摘要，不从事件正文提取身份。 */
function deviceFilter(value: unknown) {
  return typeof value === 'string' && /^[a-fA-F0-9]{64}$/.test(value) ? value : ''
}

/** 原设备与详情不同时生成随机索引，不把设备摘要复制到来源参数。 */
function deviceReference(appId: string, device: string) {
  for (const [key, item] of sources) {
    if (item.appId === appId && item.device === device) return key
  }
  /** 局域网 HTTP 页面也可以使用 getRandomValues。 */
  const key = crypto.getRandomValues(new Uint32Array(4)).join('-')
  /** 只保留最近 32 个不同条件，限制会话内存。 */
  const oldest = sources.keys().next().value
  if (sources.size >= 32 && oldest) sources.delete(oldest)
  sources.set(key, { appId, device })
  return key
}

/** 固化返回条件。相同设备复用顶层参数，未筛选和已失效的来源不借用详情设备。 */
export function saveMemorySource(query: LocationQuery, appId: string, nextDevice: unknown = query.anonymousDeviceId) {
  /** 原列表明确提交的设备筛选。 */
  const device = deviceFilter(query.anonymousDeviceId)
  /** 来源参数只记录复用标记或本次页面会话的随机索引。 */
  const deviceRef = !device ? 'none' : device === deviceFilter(nextDevice) ? 'current' : deviceReference(appId, device)
  return JSON.stringify({ ...pick(query), deviceRef })
}

/** 白名单解析来源，拒绝直接注入的设备身份及跨应用引用。 */
export function readMemorySource(query: LocationQuery, appId: string) {
  try {
    /** 未固化的首屏以及旧链接直接使用当前设备条件。 */
    const source = typeof query.entry === 'string' ? JSON.parse(query.entry) : query
    /** 返回链接允许携带的列表条件。 */
    const result: LocationQuery = pick(source)
    /** 来源仅可引用当前条件或本应用内存中的原条件。 */
    const ref = typeof query.entry === 'string' ? source.deviceRef : undefined
    /** 临时记录在硬刷新后失效。 */
    const saved = sources.get(ref)
    /** 不允许使用新设备替代已失效的原设备。 */
    const device = ref === undefined || ref === 'current' ? deviceFilter(query.anonymousDeviceId)
      : saved?.appId === appId ? saved.device : ''
    if (device) result.anonymousDeviceId = device
    return { filters: result, deviceExpired: !!ref && ref !== 'none' && !device }
  } catch {
    return { filters: {} as LocationQuery, deviceExpired: false }
  }
}
