import { mount } from '@vue/test-utils'
import { expect, it } from 'vitest'
import { parseJankMetricFilters } from '../utils/jankQuery'
import JankMetricFilterBar from './JankMetricFilterBar.vue'

it('只改算法时保留毫秒精度和洛杉矶夏令时回拨后第二个 01:30', async () => {
  /** 覆盖有秒和毫秒的起点，以及重复本地时间的终点。 */
  const range = { from: '2026-11-01T08:01:59.999Z', to: '2026-11-01T09:30:00.000Z' }
  /** 使用真实表单进行筛选。 */
  const wrapper = mount(JankMetricFilterBar, {
    props: { modelValue: parseJankMetricFilters({ metric: 'suspension_rate', ...range }), loading: false },
  })
  await wrapper.get('#metric-algorithm').setValue('frame-metrics-v1')
  await wrapper.get('form').trigger('submit')
  expect(wrapper.emitted('submit')?.[0][0]).toMatchObject({ ...range, algorithmVersion: 'frame-metrics-v1' })
  /** 用户只改结束时间时起点仍保留原值。 */
  const local = '2026-11-03T11:30'
  await wrapper.get('#metric-to').setValue(local)
  await wrapper.get('form').trigger('submit')
  expect(wrapper.emitted('submit')?.[1][0]).toMatchObject({ from: range.from, to: new Date(local).toISOString() })
  wrapper.unmount()
})
