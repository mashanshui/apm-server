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

/** 还原条件和折叠草稿不触发查询，加载期间拒绝重复提交。 */
it('恢复高级条件，折叠不丢草稿且仅提交一次', async () => {
  /** 带有高级条件的入口。 */
  const modelValue = parseJankMetricFilters({ channel: 'demo' })
  /** 真实表单和原生折叠控件。 */
  const wrapper = mount(JankMetricFilterBar, { props: { modelValue } })
  /** 当前筛选区。 */
  const panel = wrapper.get('details').element as HTMLDetailsElement
  expect(panel.open).toBe(true)
  await wrapper.get('#metric-channel').setValue('edited')
  panel.open = false
  expect(wrapper.emitted('submit')).toBeUndefined()
  await wrapper.get('form').trigger('submit')
  await wrapper.setProps({ loading: true })
  await wrapper.get('form').trigger('submit')
  expect(wrapper.emitted('submit')).toHaveLength(1)
  expect(wrapper.emitted('submit')?.[0][0]).toMatchObject({ channel: 'edited' })
  wrapper.unmount()
})
