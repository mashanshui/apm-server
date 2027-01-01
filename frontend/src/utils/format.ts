import type { CrashStatus } from '../types/crash'

const numberFormatter = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 })
const percentFormatter = new Intl.NumberFormat('zh-CN', {
  style: 'percent',
  minimumFractionDigits: 1,
  maximumFractionDigits: 1,
})

export function formatNumber(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : numberFormatter.format(value)
}

export function formatPerThousand(value: number | null | undefined): string {
  return value === null || value === undefined ? '不可计算' : `${numberFormatter.format(value)}‰`
}

export function formatPercent(value: number | null | undefined): string {
  return value === null || value === undefined ? '不可计算' : percentFormatter.format(value)
}

export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return '—'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  return new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).format(date)
}

export function formatDate(value: string | null | undefined): string {
  if (!value) {
    return '—'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  return new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date)
}

export function statusLabel(status: CrashStatus | null | undefined): string {
  switch (status) {
    case 'ok':
      return '数据正常'
    case 'no_data':
      return '无数据'
    case 'denominator_insufficient':
      return '分母不足'
    default:
      return status || '未知状态'
  }
}

export function statusTone(status: CrashStatus | null | undefined): 'success' | 'warning' | 'danger' {
  switch (status) {
    case 'ok':
      return 'success'
    case 'no_data':
    case 'denominator_insufficient':
      return 'warning'
    default:
      return 'danger'
  }
}

export function metricValue(
  value: number | null | undefined,
  status: CrashStatus | null | undefined,
  kind: 'number' | 'perThousand' | 'percent',
): string {
  if ((kind === 'perThousand' || kind === 'percent') && (value === null || value === undefined)) {
    return status === 'no_data' ? '无数据' : '不可计算'
  }
  if (kind === 'perThousand') {
    return formatPerThousand(value)
  }
  if (kind === 'percent') {
    return formatPercent(value)
  }
  return formatNumber(value)
}

export function toDateTimeLocal(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  const offset = date.getTimezoneOffset() * 60_000
  return new Date(date.getTime() - offset).toISOString().slice(0, 16)
}

export function fromDateTimeLocal(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toISOString()
}

/** 应用成员角色中文映射表。 */
export const APP_ROLE_LABELS: Record<'OWNER' | 'ADMIN' | 'DEVELOPER' | 'VIEWER', string> = {
  OWNER: '所有者',
  ADMIN: '管理员',
  DEVELOPER: '开发者',
  VIEWER: '查看者',
}

/**
 * 将后端应用角色枚举格式化为统一中文标签。
 *
 * @param role 应用角色代码
 * @returns 规范中文角色名，空值返回破折号
 */
export function formatAppRole(role: string | null | undefined): string {
  if (!role) return '—'
  const normalized = role.toUpperCase() as keyof typeof APP_ROLE_LABELS
  return APP_ROLE_LABELS[normalized] ?? role
}

/**
 * 将后端数据源标识格式化为规范展示文案。
 *
 * @param source 数据源标识（如 clickhouse、memory）
 * @returns 规范数据源名称
 */
export function formatDataSource(source: string | null | undefined): string {
  if (!source) return '—'
  const normalized = source.trim().toLowerCase()
  if (normalized === 'clickhouse') return 'ClickHouse'
  if (normalized === 'memory' || normalized === 'in_memory' || normalized === 'in-memory') return '内存联调'
  return source
}

/** 指标多维分析维度中文映射表。 */
const METRIC_DIMENSION_LABELS: Record<string, string> = {
  scene: '页面场景',
  deviceModel: '设备型号',
  device_model: '设备型号',
  appVersion: '应用版本',
  app_version: '应用版本',
  osVersion: '系统版本',
  os_version: '系统版本',
  algorithmVersion: '算法版本',
  algorithm_version: '算法版本',
  processName: '进程名称',
  process_name: '进程名称',
}

/**
 * 将指标维度英文键格式化为中文展示名。
 *
 * @param dimension 维度英文键
 * @returns 中文维度名
 */
export function formatMetricDimension(dimension: string | null | undefined): string {
  if (!dimension) return '—'
  return METRIC_DIMENSION_LABELS[dimension] ?? dimension
}

/**
 * 将指标行或卡片状态枚举格式化为中文短状态。
 *
 * @param status 原始状态枚举（如 ok、no_data）
 * @returns 中文状态文本
 */
export function formatMetricStatus(status: string | null | undefined): string {
  if (!status) return '—'
  switch (status.trim().toLowerCase()) {
    case 'ok':
      return '正常'
    case 'no_data':
      return '无数据'
    case 'denominator_insufficient':
      return '分母不足'
    case 'degraded':
      return '已降级'
    default:
      return status
  }
}

/**
 * 将查询 Token 状态枚举格式化为中文标签。
 *
 * @param status Token 状态枚举（ACTIVE / EXPIRED / REVOKED）
 * @returns 中文状态标签
 */
export function formatTokenStatus(status: string | null | undefined): string {
  if (!status) return '—'
  switch (status.trim().toUpperCase()) {
    case 'ACTIVE':
      return '生效中'
    case 'EXPIRED':
      return '已过期'
    case 'REVOKED':
      return '已撤销'
    default:
      return status
  }
}

/**
 * 将毫秒数值转换为轻量人读时间换算提示（不改变原始提交值）。
 *
 * @param ms 毫秒数值
 * @returns 人读时间提示，非法或非正值返回空字符串
 */
export function formatDurationHint(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || !Number.isFinite(ms) || ms < 0) {
    return ''
  }
  /** 保留最多一位小数并去掉无意义尾随零。 */
  const formatUnit = (value: number, unit: string) => {
    const rounded = Number.isInteger(value) ? String(value) : value.toFixed(1).replace(/\.0$/, '')
    return `约 ${rounded} ${unit}`
  }
  if (ms < 1000) return `${Math.round(ms)} 毫秒`
  if (ms < 60_000) return formatUnit(ms / 1000, '秒')
  if (ms < 3_600_000) return formatUnit(ms / 60_000, '分钟')
  if (ms < 86_400_000) return formatUnit(ms / 3_600_000, '小时')
  return formatUnit(ms / 86_400_000, '天')
}

/**
 * 格式化补零公历日期（YYYY-MM-DD），替代无补零的 toLocaleDateString。
 *
 * @param value ISO 时间字符串
 * @returns YYYY-MM-DD 格式字符串，无效输入返回破折号
 */
export function formatCalendarDate(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

/**
 * 格式化补零公历日期时间（YYYY-MM-DD HH:mm）。
 *
 * @param value ISO 时间字符串
 * @returns YYYY-MM-DD HH:mm 格式字符串，无效输入返回破折号
 */
export function formatCalendarDateTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  const hour = String(date.getHours()).padStart(2, '0')
  const minute = String(date.getMinutes()).padStart(2, '0')
  return `${year}-${month}-${day} ${hour}:${minute}`
}

/** 修改、保存报告与测试结果分别展示。 */
export const repairStates: Record<string, string> = { NOT_REQUESTED: '未请求修复', NOT_APPLICABLE: '未执行修改', APPLIED: '已修改代码', PARTIAL: '部分修改完成', CONFLICT: '工作区冲突', FAILED: '修改失败或已撤回' }
/** 自报测试结果不能冒充平台独立验证。 */
export const verificationStates: Record<string, string> = { PASSED: '宿主验证通过', FAILED: '验证失败', NOT_RUN: '尚未验证' }
