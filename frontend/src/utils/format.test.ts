import { describe, expect, it } from 'vitest'
import {
  formatAppRole,
  formatCalendarDate,
  formatCalendarDateTime,
  formatDataSource,
  formatDurationHint,
  formatMetricDimension,
  formatMetricStatus,
  formatTokenStatus,
} from './format'

describe('format utilities', () => {
  it('将应用角色映射为统一中文名称', () => {
    expect(formatAppRole('OWNER')).toBe('所有者')
    expect(formatAppRole('ADMIN')).toBe('管理员')
    expect(formatAppRole('DEVELOPER')).toBe('开发者')
    expect(formatAppRole('VIEWER')).toBe('查看者')
    expect(formatAppRole(null)).toBe('—')
  })

  it('将数据来源、维度、状态与 Token 状态映射为规范中文', () => {
    expect(formatDataSource('clickhouse')).toBe('ClickHouse')
    expect(formatDataSource('memory')).toBe('内存联调')
    expect(formatMetricDimension('scene')).toBe('页面场景')
    expect(formatMetricDimension('deviceModel')).toBe('设备型号')
    expect(formatMetricDimension('appVersion')).toBe('应用版本')
    expect(formatMetricStatus('ok')).toBe('正常')
    expect(formatMetricStatus('no_data')).toBe('无数据')
    expect(formatTokenStatus('ACTIVE')).toBe('生效中')
    expect(formatTokenStatus('EXPIRED')).toBe('已过期')
    expect(formatTokenStatus('REVOKED')).toBe('已撤销')
  })

  it('将毫秒数值转换为人读时间提示并保持非法输入安全', () => {
    expect(formatDurationHint(500)).toBe('500 毫秒')
    expect(formatDurationHint(15_000)).toBe('约 15 秒')
    expect(formatDurationHint(300_000)).toBe('约 5 分钟')
    expect(formatDurationHint(3_600_000)).toBe('约 1 小时')
    expect(formatDurationHint(null)).toBe('')
    expect(formatDurationHint(-1)).toBe('')
  })

  it('输出补零日期与日期时间', () => {
    expect(formatCalendarDate('2026-01-05T03:04:00Z')).toMatch(/^2026-01-0[45]$/)
    expect(formatCalendarDateTime('2026-01-05T03:04:00Z')).toMatch(/^2026-01-0[45] \d{2}:\d{2}$/)
    expect(formatCalendarDate('invalid')).toBe('—')
    expect(formatCalendarDateTime(null)).toBe('—')
  })
})
