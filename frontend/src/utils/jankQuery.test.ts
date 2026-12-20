import { describe, expect, it } from 'vitest'
import {
  createDefaultJankFilters,
  createDefaultJankMetricFilters,
  jankFiltersToQuery,
  jankMetricFiltersToQuery,
  normalizeJankMetricFilters,
  parseJankFilters,
  parseJankMetricFilters,
  toJankApiFilters,
  toJankMetricApiFilters,
} from './jankQuery'

describe('卡顿 URL 查询状态', () => {
  it('公共筛选完整往返并忽略空参数', () => {
    const query = {
      from: '2026-08-27T00:00:00Z',
      to: '2026-08-27T12:00:00Z',
      appVersion: '3.2.0',
      channel: '  ',
      scene: 'checkout',
      algorithmVersion: 'jank-v1',
      fingerprint: 'fp/a',
      interval: 'day',
    }
    const filters = parseJankFilters(query)
    expect(filters.channel).toBe('')
    expect(filters.interval).toBe('day')
    expect(jankFiltersToQuery(filters)).toMatchObject({
      from: query.from,
      to: query.to,
      appVersion: '3.2.0',
      scene: 'checkout',
      algorithmVersion: 'jank-v1',
      fingerprint: 'fp/a',
      interval: 'day',
    })
    expect(jankFiltersToQuery(filters)).not.toHaveProperty('channel')
    expect(toJankApiFilters(filters, 'next/1')).toMatchObject({
      limit: 50,
      timeoutMs: 2_000,
      cursor: 'next/1',
      fingerprint: 'fp/a',
    })
  })

  it('默认查询最近 24 小时且使用小时粒度', () => {
    const defaults = createDefaultJankFilters(new Date('2026-08-27T12:00:00.000Z'))
    expect(defaults.from).toBe('2026-08-26T12:00:00.000Z')
    expect(defaults.to).toBe('2026-08-27T12:00:00.000Z')
    expect(defaults.interval).toBe('hour')
  })

  it('指标白名单回退并将挂起率固定为 UTC day', () => {
    const parsed = parseJankMetricFilters({
      metric: 'suspension_rate',
      interval: 'hour',
      dimension: 'scene',
      scene: 'checkout',
      from: '',
      to: '',
    }, new Date('2026-08-27T12:00:00.000Z'))
    expect(parsed.metric).toBe('suspension_rate')
    expect(parsed.interval).toBe('day')
    expect(parsed.dimension).toBe('deviceModel')
    expect(parsed.scene).toBe('')

    const invalid = parseJankMetricFilters({ metric: 'cpu', interval: 'week', dimension: 'sql' })
    expect(invalid.metric).toBe('fps')
    expect(invalid.interval).toBe('hour')
    expect(invalid.dimension).toBe('scene')
  })

  it('指标筛选序列化前执行组合规范化', () => {
    const filters = {
      ...createDefaultJankMetricFilters(new Date('2026-08-27T12:00:00.000Z')),
      metric: 'suspension_rate' as const,
      interval: 'hour' as const,
      dimension: 'scene' as const,
      scene: 'checkout',
    }
    expect(normalizeJankMetricFilters(filters)).toMatchObject({
      interval: 'day',
      dimension: 'deviceModel',
      scene: '',
    })
    expect(jankMetricFiltersToQuery(filters)).toMatchObject({
      metric: 'suspension_rate',
      interval: 'day',
      dimension: 'deviceModel',
    })
    expect(toJankMetricApiFilters(filters)).not.toHaveProperty('scene')
  })
})

import { bucketWindow, issueOrder } from './jankQuery'

it('概述使用次数降序和绝对窗口交集，列表默认最近发生', () => {
  // 跨时区桶边界。
  const form = parseJankFilters({from:'2026-01-01T00:30:00Z',to:'2026-01-02T00:00:00Z',scene:'home'})
  expect(bucketWindow(form,'2026-01-01T00:00:00Z','2026-01-01T01:00:00Z')).toMatchObject({
    from:'2026-01-01T00:30:00.000Z',to:'2026-01-01T01:00:00.000Z',scene:'home'})
  expect(issueOrder({page:'3',order:'asc'},true)).toEqual({page:1,sortBy:'eventCount',order:'desc'})
  expect(issueOrder({})).toEqual({page:1,sortBy:'lastSeenAt',order:'desc'})
})

import {metricIssueQuery} from './jankQuery'
it('按兼容维度下钻，排除算法与挂起率场景',()=>{
  // FPS 场景覆盖，保留平台条件。
  const form=parseJankMetricFilters({algorithmVersion:'v1',scene:'before',channel:'demo'})
  expect(metricIssueQuery(form,'after')).toEqual({from:form.from,to:form.to,scene:'after',channel:'demo'})
  expect(metricIssueQuery({...form,metric:'suspension_rate',dimension:'deviceModel'},'Pixel')).toEqual({
    from:form.from,to:form.to,channel:'demo',deviceModel:'Pixel'})
})

it('挂起窗口成对补齐，完整输入交给原校验，FPS 保持滚动一天', () => {
  // 固定今日，避免宿主时区改变绝对窗口。
  const now = new Date('2026-08-27T12:00:00Z')
  for (const range of [ {}, { from: '2020-01-01' }, { to: '2020-01-01' }, { from: ' ', to: 'old' }, { from: 'old', to: '' }] as import('vue-router').LocationQuery[]) {
    expect(parseJankMetricFilters({ ...range, metric: 'suspension_rate', channel: 'demo' }, now)).toMatchObject({
      from: '2026-08-21T00:00:00.000Z', to: '2026-08-28T00:00:00.000Z', channel: 'demo',
    })
  }
  for (const range of [{ from: '2026-08-27T08:00:00Z', to: '2026-08-27T09:00:00Z' }, { from: 'bad', to: 'earlier' }]) {
    expect(parseJankMetricFilters({ ...range, metric: 'suspension_rate' }, now)).toMatchObject(range)
  }
  expect(parseJankMetricFilters({}, now)).toMatchObject({ from: '2026-08-26T12:00:00.000Z', to: now.toISOString() })
})
