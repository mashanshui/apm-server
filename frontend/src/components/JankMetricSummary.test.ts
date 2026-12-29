import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import JankMetricSummary from './JankMetricSummary.vue'

describe('JankMetricSummary', () => {
  it('分离挂起率卡片数值与长单位以避免孤字断行', () => {
    const wrapper = mount(JankMetricSummary, {
      props: {
        metric: 'suspension_rate',
        response: {
          appId: 'demo',
          from: '2026-08-20T00:00:00Z',
          to: '2026-08-27T00:00:00Z',
          status: 'ok',
          dataSource: 'clickhouse',
          metrics: [
            {
              algorithmVersion: 'frame-metrics-v1',
              status: 'ok',
              averageSecondsPerHour: 1.45,
              p50SecondsPerHour: 1.2,
              p90SecondsPerHour: 2.35,
              p99SecondsPerHour: 4.1,
              totalRecords: 1200,
              validDeviceDayRecords: 420,
            },
          ],
        },
      },
    })
    expect(wrapper.text()).toContain('单位：秒/小时前台时长')
    const strongs = wrapper.findAll('.metric-stat strong').map((el) => el.text())
    expect(strongs).toEqual(['1.45', '1.2', '2.35', '4.1', '1,200', '420'])
  })
})
