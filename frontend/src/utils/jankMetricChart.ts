import type { JankMetric, MetricTrendPoint } from '../types/jank'

const fields = ['average', 'p50', 'p90', 'p99'] as const
const labels: Record<typeof fields[number], string> = { average: '平均值', p50: 'P50', p90: 'P90', p99: 'P99' }

export interface JankMetricChartSeries {
  name: string
  /** 所属算法版本，用于多算法对比时区分线型。 */
  algorithmVersion: string
  data: (number | null)[]
}

/**
 * 从趋势点中选择默认主算法：优先 `frame-metrics-v1`，否则返回排序后的首个可用算法。
 *
 * @param points 趋势点集合
 * @returns 主算法版本标识，空数据时返回 null
 */
export function pickPrimaryAlgorithm(points: MetricTrendPoint[]): string | null {
  const versions = [...new Set(points.map((point) => point.algorithmVersion).filter(Boolean))].sort()
  if (versions.length === 0) return null
  if (versions.includes('frame-metrics-v1')) return 'frame-metrics-v1'
  return versions[0]
}

export function buildMetricChartData(metric: JankMetric, points: MetricTrendPoint[]): {
  buckets: string[]
  series: JankMetricChartSeries[]
} {
  const buckets = [...new Set(points.map((point) => point.bucketStart))]
  const versions = [...new Set(points.map((point) => point.algorithmVersion))].sort()
  const series = versions.flatMap((version) => fields.map((field) => ({
    name: `${version} · ${labels[field]}`,
    algorithmVersion: version,
    data: buckets.map((bucket) => {
      const point = points.find((item) => item.bucketStart === bucket && item.algorithmVersion === version)
      if (!point || !point.validRecords) return null
      if (metric === 'fps') return field === 'average' ? point.averageFps : point[`${field}Fps`]
      return field === 'average' ? point.averageSecondsPerHour : point[`${field}SecondsPerHour`]
    }),
  })))
  return { buckets, series }
}

/** 挂起趋势的类别名同时用于横轴与默认轴提示框。 */
export function suspensionDate(bucket: string): string {
  return new Date(bucket).toISOString().slice(0, 10) + ' UTC'
}
