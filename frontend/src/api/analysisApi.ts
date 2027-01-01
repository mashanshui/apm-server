import { ApiError, pathSegment, requestBlob, requestJson } from './http'
import type { AnalysisRepairRecord, AnalysisReport } from '../types/analysis'

/** Crash 分析 Skill 下载结果。 */
export interface SkillDownloadResult {
  /** 压缩包二进制内容。 */
  blob: Blob
  /** 最终保存的文件名。 */
  fileName: string
}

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

  /**
   * 下载预填当前访问平台地址的 Crash 分析 Skill 安装包。
   *
   * @param platformUrl 当前浏览器站点根地址（含部署前缀，不含查询参数与片段）
   * @param signal 可选请求取消信号
   * @returns 压缩包 Blob 及建议保存文件名
   */
  async downloadCrashAnalyzeSkill(platformUrl: string, signal?: AbortSignal): Promise<SkillDownloadResult> {
    /** 去除首尾空白后的平台地址。 */
    const normalizedUrl = platformUrl.trim()
    /** 带可选 platformUrl 参数的受鉴权下载路径。 */
    const path = normalizedUrl
      ? `/api/v1/agent-skills/apm-crash-analyze/download?platformUrl=${encodeURIComponent(normalizedUrl)}`
      : '/api/v1/agent-skills/apm-crash-analyze/download'
    /** 后端返回的二进制包及附件头文件名。 */
    const { blob, fileName } = await requestBlob(path, { signal, cache: 'no-store' })
    /** 未解析出附件名时兜底使用稳定默认包名。 */
    const resolvedName = fileName || 'apm-crash-analyze.zip'
    console.info('[analysisApi] Crash 分析 Skill 安装包拉取完成', { fileName: resolvedName, size: blob.size })
    return { blob, fileName: resolvedName }
  },
}
