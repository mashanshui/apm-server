import { describe, expect, it } from 'vitest'
import type { MetricTrendPoint } from '../types/jank'
import { buildMetricChartData, pickPrimaryAlgorithm, suspensionDate } from './jankMetricChart'

function fpsPoint(bucketStart: string, version: string, average: number | null): MetricTrendPoint {
  return {
    bucketStart, bucketEnd: bucketStart, algorithmVersion: version, totalRecords: 1, validRecords: average === null ? 0 : 1,
    averageFps: average, p50Fps: average, p90Fps: average, p99Fps: average,
    averageSecondsPerHour: null, p50SecondsPerHour: null, p90SecondsPerHour: null, p99SecondsPerHour: null,
    status: average === null ? 'no_valid_data' : 'ok',
  }
}

describe('buildMetricChartData', () => {
  it('按算法版本隔离系列并以 null 保留缺失时间桶', () => {
    const first = '2026-08-15T10:00:00Z'
    const second = '2026-08-15T11:00:00Z'
    const data = buildMetricChartData('fps', [fpsPoint(first, 'fps-v1', 50), fpsPoint(second, 'fps-v2', 0)])
    expect(data.buckets).toEqual([first, second])
    expect(data.series.find((item) => item.name === 'fps-v1 · 平均值')?.data).toEqual([50, null])
    expect(data.series.find((item) => item.name === 'fps-v2 · 平均值')?.data).toEqual([null, 0])
  })
})

it.each([31, 32])('展示 %i 日双算法末日，不将缺失值填零', days => {
  // 用 UTC 日期构造双算法序列。
  const points = Array.from({ length: days }, (_, i) => ['frame-metrics-v1', 'suspension-v1'].map(version => ({
    ...fpsPoint(new Date(Date.UTC(2026, 7, 1 + i)).toISOString(), version, 0), averageSecondsPerHour: i,
  }))).flat()
  const chart = buildMetricChartData('suspension_rate', points)
  expect(chart.buckets).toHaveLength(days)
  expect(chart.series.filter(s => s.name.includes('平均值')).map(s => s.data.at(-1))).toEqual([days - 1, days - 1])
  expect(suspensionDate(chart.buckets[26])).toBe('2026-08-27 UTC')
  expect(buildMetricChartData('suspension_rate', points.slice(1)).series[0].data[0]).toBeNull()
})

it('多算法并存时优先选择 frame-metrics-v1，否则取首个可用算法', () => {
  expect(pickPrimaryAlgorithm([
    fpsPoint('2026-08-15T10:00:00Z', 'suspension-v1', 1),
    fpsPoint('2026-08-15T10:00:00Z', 'frame-metrics-v1', 2),
  ])).toBe('frame-metrics-v1')
  expect(pickPrimaryAlgorithm([
    fpsPoint('2026-08-15T10:00:00Z', 'custom-v2', 1),
    fpsPoint('2026-08-15T10:00:00Z', 'alpha-v1', 2),
  ])).toBe('alpha-v1')
  expect(pickPrimaryAlgorithm([])).toBeNull()
})
