import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import StackTrace from './StackTrace.vue'

describe('StackTrace', () => {
  it('renders the sanitized throwable chain and application frame marker', () => {
    const wrapper = mount(StackTrace, {
      props: {
        crash: {
          kind: 'jvm',
          fatal: true,
          throwableChain: [{
            type: 'java.lang.IllegalStateException',
            message: 'sanitized message',
            frames: [{
              className: 'com.example.PaymentActivity',
              methodName: 'submit',
              fileName: 'PaymentActivity.kt',
              lineNumber: 120,
              applicationFrame: true,
            }],
          }],
        },
      },
    })

    expect(wrapper.text()).toContain('java.lang.IllegalStateException')
    expect(wrapper.text()).toContain('sanitized message')
    expect(wrapper.text()).toContain('PaymentActivity.kt:120')
    expect(wrapper.text()).toContain('APP')
  })
})

it('优先还原，历史副本缺失时解释禁用原因', async () => {
  // 模拟已还原旧事件。
  const viewer = mount(StackTrace, { props: { restored: 'at app.Main.run()', packageName: 'app' } })
  expect(viewer.get('.frame-app').text()).toBe('APP')
  expect(viewer.get('button[disabled]').attributes('title')).toContain('未保留')
  await viewer.setProps({ crash: { kind: 'jvm', fatal: true, throwableChain: [{ type: 'Example', message: null, frames: [] }] } })
  await viewer.findAll('.segmented-control button')[1].trigger('click')
  expect(viewer.text()).toContain('Example')
})
