/** 单事件分析使用的稳定路径与协议类型。 */
export type AnalysisEventType = 'crash' | 'anr' | 'jank' | 'memory-leak'

/** 挂接到主分析报告下的追加修复正文，均按纯文本展示。 */
export interface AnalysisRepairResult {
  /** 固定版本。 */ schemaVersion: 6
  /** 所挂接的主报告标识。 */ reportId: string
  /** 事件类型。 */ eventType: AnalysisEventType
  /** 当前事件。 */ eventId: string
  /** 本次修复与验证简述。 */ summary: string
  /** 宿主自报来源，无法核验的值为空。 */ execution: AnalysisResult['execution']
  /** 宿主自报修改结果，不含未请求状态。 */ repair: NonNullable<AnalysisResult['repair']>
  /** 宿主自报验证命令与退出码。 */ verification: NonNullable<AnalysisResult['verification']>
}

/** 挂接在单份分析报告下的追加修复记录，过期后仅保留元数据。 */
export interface AnalysisRepairRecord {
  /** 稳定修复记录标识。 */ repairId: string
  /** 所挂接的主报告标识。 */ reportId: string
  /** 应用归属。 */ appId: string
  /** 事件类型。 */ eventType: AnalysisEventType
  /** 事件归属。 */ eventId: string
  /** 来源 Token 删除后名称为空。 */ tokenName: string | null
  /** 修复提交时间。 */ createdAt: string
  /** 仅支持当前版本。 */ schemaVersion: 6
  /** 正文摘要哈希。 */ resultSha256?: string
  /** 修改状态。 */ repairStatus: NonNullable<AnalysisResult['repair']>['status']
  /** 验证状态。 */ verificationStatus: NonNullable<AnalysisResult['verification']>['status']
  /** 正文保留期。 */ contentExpired: boolean
  /** 未过期的当前版本修复正文。 */ result: AnalysisRepairResult | null
}

/** 单事件报告，过期记录只保留元数据，可挂接多条后续修复记录。 */
export interface AnalysisReport {
  /** 稳定标识。 */ reportId: string
  /** 应用归属。 */ appId: string
  /** 事件类型。 */ eventType: AnalysisEventType
  /** 事件归属。 */ eventId: string
  /** 原始提交时间。 */ createdAt: string
  /** 来源 Token 删除后名称为空。 */ tokenName: string | null
  /** 仅支持当前版本。 */ schemaVersion: 6
  /** 原证据标识。 */ evidenceId: string
  /** 正文保留期。 */ contentExpired: boolean
  /** 未过期的当前版本报告。 */ result: AnalysisResult | null
  /** 按时间倒序挂接的后续修复与验证记录。 */ repairs?: AnalysisRepairRecord[]
}

/** 所有报告均按纯文本展示。 */
export interface AnalysisResult {
  /** 固定版本。 */ schemaVersion: 6
  /** 当前证据。 */ evidenceId: string
  /** 事件类型。 */ eventType: AnalysisEventType
  /** 当前事件。 */ eventId: string
  /** 证据不足仍可正常完成。 */ conclusion: 'ROOT_CAUSE_CANDIDATE' | 'INSUFFICIENT_EVIDENCE'
  /** 人可读摘要。 */ summary: string
  /** 根因候选。 */ candidates: { title: string; reason: string; evidenceRefs: string[] }[]
  /** 相对源码引用；片段自报及提交时检查分别标记。 */ sourceRefs: { path: string; startLine: number; endLine: number; snippet: string; snippetSha256: string; metadataSource?: 'HOST_REPORTED'; currentCheck?: 'CURRENT_MATCH' | 'CURRENT_DIFFERENT' | 'UNAVAILABLE' }[]
  /** 缺失事实。 */ unknowns: string[]
  /** 推断风险。 */ risks: string[]
  /** 未执行修复建议。 */ fixSuggestions: string[]
  /** 未执行验证建议。 */ validationSuggestions: string[]
  /** 宿主自报来源，无法核验的值为空。 */ execution: { providerId?: string | null; modelId?: string | null; mode?: 'HOST_AGENT'; host?: string | null; hostVersion?: string | null; toolVersion?: string | null; metadataSource?: string }
  /** 修改由宿主报告。 */ repair?: { status: 'NOT_REQUESTED' | 'NOT_APPLICABLE' | 'APPLIED' | 'PARTIAL' | 'CONFLICT' | 'FAILED'; files: { path: string; summary?: string }[]; reason: string; metadataSource?: 'HOST_REPORTED' }
  /** 宿主自报命令，不证明验证后代码仍未变化。 */ verification?: { status: 'PASSED' | 'FAILED' | 'NOT_RUN'; metadataSource: 'HOST_REPORTED'; commands: { command: string; exitCode: number; summary: string }[]; reason: string }
  /** 缺失计数和费用保持未知。 */ usage: { inputTokens: number | null; outputTokens: number | null; cacheReadTokens: number | null; cacheWriteTokens: number | null; cost: null }
}
