import { mount } from '@vue/test-utils'
import { ref } from 'vue'
import { expect, it, vi } from 'vitest'
import { observationStyle, singleIndex, useTrendResize } from './trendDisplay'

/** 数值零是观测，空值不连线，首尾朝内。 */
it('各条序列独立标注首尾，缺样保持间断', () => {
  expect(observationStyle([0, null], '零').label).toMatchObject({ align: 'left' })
  expect(observationStyle([null, 1], '末桶').label).toMatchObject({ align: 'right' })
  expect(singleIndex([null, null])).toBe(-1)
  expect(observationStyle([1, null, 0], '多点')).toMatchObject({ connectNulls: false, label: { show: false } })
})

/** 侧栏调整或折叠恢复只重绘可见画布。 */
it('容器恢复尺寸后调整，卸载时释放监听', () => {
  /** 模拟浏览器的尺寸回调。 */
  let notify!: () => void
  /** 销毁检查。 */
  const disconnect = vi.fn()
  /** 图表重绘记录。 */
  const resize = vi.fn()
  vi.stubGlobal('ResizeObserver', class {
    /** 保存尺寸变化回调。 */
    constructor(callback: () => void) { notify = callback }
    /** 观察当前画布。 */
    observe = vi.fn()
    /** 释放监听。 */
    disconnect = disconnect
  })
  /** 折叠面板内的画布。 */
  const wrapper = mount({
    template: '<div ref="element"></div>',
    /** 注册生命周期。 */
    setup() {
      /** 图表容器。 */
      const element = ref<HTMLDivElement | null>(null)
      useTrendResize(element, resize)
      return { element }
    },
  })
  notify()
  expect(resize).not.toHaveBeenCalled()
  Object.defineProperties(wrapper.element, { clientWidth: { value: 500 }, clientHeight: { value: 220 } })
  notify()
  expect(resize).toHaveBeenCalledTimes(1)
  wrapper.unmount()
  expect(disconnect).toHaveBeenCalledOnce()
  vi.unstubAllGlobals()
})
