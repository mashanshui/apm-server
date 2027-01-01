import { ApiError, pathSegment, requestJson } from './http'
import type { AnalysisRepairRecord, AnalysisReport } from '../types/analysis'

/**
 * 校验单条挂接修复记录的协议版本、归属与过期正文边界。
 *
 * @param repair 单条追加修复记录
 * @param appId 期望应用标识
 * @param eventId 期望事件标识
 * @param reportId 期望所属主报告标识
 * @returns 校验非法时返回 true
 */
function isInvalidRepair(repair: AnalysisRepairRecord, appId: string, eventId: string, reportId: string): boolean {
  if (!repair || repair.schemaVersion !== 5 || repair.appId !== appId || repair.eventId !== eventId || repair.reportId !== reportId) {
    return true
  }
  if (repair.contentExpired) return Boolean(repair.result)
  const body = repair.result
  return !body || body.schemaVersion !== 5 || body.reportId !== reportId || body.eventId !== eventId
    || body.execution?.toolVersion !== '0.6.0'
}

/** 网页仅通过 Session 读取报告及挂接修复记录。 */
export const analysisApi = {
  /** 核对事件身份、协议版本及挂接修复归属，拒绝所有旧格式。 */
  async list(appId: string, eventId: string, page = 0, signal?: AbortSignal): Promise<AnalysisReport[]> {
    /** 固定每页二十条。 */
    const path = `/api/v1/apps/${pathSegment(appId)}/crashes/events/${pathSegment(eventId)}/analysis-reports?page=${page}&size=20`
    /** 未经过浏览器持久化的报告。 */
    const items = await requestJson<AnalysisReport[]>(path, { signal, cache: 'no-store' })
    if (!Array.isArray(items) || items.some(item => {
      /** 过期记录仍须校验版本和证据标识。 */
      const result = item.result
      if (item.schemaVersion !== 5 || !item.evidenceId || item.appId !== appId || item.eventId !== eventId) return true
      if (item.repairs !== undefined && (!Array.isArray(item.repairs)
        || item.repairs.some(repair => isInvalidRepair(repair, appId, eventId, item.reportId)))) return true
      if (item.contentExpired) return Boolean(result)
      return !result || result.schemaVersion !== 5 || result.eventId !== eventId || !result.evidenceId
        || result.evidenceId !== item.evidenceId || 'runId' in result || result.execution?.toolVersion !== '0.6.0'
    })) throw new ApiError({ status: 502, code: 'PROTOCOL_INVALID', message: '分析报告格式或归属不正确' })
    return items.map(item => ({ ...item, repairs: item.repairs ?? [] }))
  },
}
