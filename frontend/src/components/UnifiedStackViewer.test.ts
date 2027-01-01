import { mount } from '@vue/test-utils'
import { expect, it } from 'vitest'
import UnifiedStackViewer from './UnifiedStackViewer.vue'
import { textLines } from '../utils/stackCollapse'

it('局部与全局展开互不残留，行号与徽标不参与朗读', async () => {
  // 两段由业务帧隔开。
  const run = 'at a\nat b\nat c'
  const viewer = mount(UnifiedStackViewer, { props: { raw: textLines(run + '\nat app.C.f()\n' + run, 'app') } })
  expect(viewer.get('.frame-app').attributes('aria-hidden')).toBe('true')
  expect(viewer.get('.frame-index').attributes('aria-hidden')).toBe('true')
  expect(viewer.findAll('.stack-row')).toHaveLength(5)
  await viewer.get('.fold').trigger('click')
  expect(viewer.findAll('.stack-row')).toHaveLength(6)
  await viewer.get('input').setValue(true)
  expect(viewer.findAll('.stack-row')).toHaveLength(7)
  await viewer.get('input').setValue(false)
  expect(viewer.findAll('.stack-row')).toHaveLength(5)
  expect(viewer.get('.stack-wrap-toggle').attributes('aria-pressed')).toBe('true')
  await viewer.get('.stack-wrap-toggle').trigger('click')
  expect(viewer.find('.nowrap').exists()).toBe(true)
})

it('切换原始与还原视角后不沿用上一份堆栈的文本选区', async () => {
  // 两份堆栈行数相同，覆盖按行号复用节点的情况。
  const viewer = mount(UnifiedStackViewer, {
    attachTo: document.body,
    props: { raw: textLines('at a.b()\nat c.d()'), restored: textLines('at app.Home.run()\nat app.Main.start()') },
  })
  // 浏览器在原文本节点被复用时可能继续保留跨行选区。
  const selection = window.getSelection()!
  try {
    for (const index of [1, 0]) {
      // 从第一行选到第二行，再切换堆栈视角。
      const rows = viewer.findAll('.stack-text')
      selection.setBaseAndExtent(rows[0].element, 0, rows[1].element, 1)
      expect(selection.isCollapsed).toBe(false)
      await viewer.findAll('.segmented-control button')[index].trigger('click')
      expect(selection.toString()).toBe('')
    }
  } finally {
    selection.removeAllRanges()
    viewer.unmount()
  }
})
