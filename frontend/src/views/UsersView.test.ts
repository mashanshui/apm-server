import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { platformUserApi as api } from '../api/platformUserApi'
import { useSessionStore } from '../stores/session'
import type { PlatformUser } from '../types/platformUser'
import UsersView from './UsersView.vue'

vi.mock('../api/platformUserApi', () => ({
  platformUserApi: { list: vi.fn(), create: vi.fn(), rename: vi.fn(), reset: vi.fn(), status: vi.fn() },
}))
enableAutoUnmount(afterEach)

/** 合成用户。 */
const user: PlatformUser = {
  id: 'target', email: 'sample@example.org', displayName: '成员', platformAdmin: false,
  status: 'ACTIVE', createdAt: '2026-01-01', updatedAt: '2026-01-01',
}
/** 默认分页。 */
const page = { items: [user], page: 1, size: 20, totalItems: 1, totalPages: 1 }

beforeEach(() => {
  setActivePinia(createPinia())
  vi.resetAllMocks()
  useSessionStore().user = { ...user, id: 'admin', platformAdmin: true }
  vi.mocked(api.list).mockResolvedValue(page)
})

/** 挂载真实分页组件。 */
async function render() {
  /** 隔离导航请求。 */
  const wrapper = mount(UsersView, { global: { stubs: {
    AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
  } } })
  await flushPromises()
  return wrapper
}

it('普通用户不发请求', async () => {
  useSessionStore().user!.platformAdmin = false
  /** 无权页面。 */
  const wrapper = await render()
  expect(wrapper.text()).toContain('返回我的应用')
  expect(api.list).not.toHaveBeenCalled()
  expect(wrapper.find('form').exists()).toBe(false)
})

it('校验创建、随机密码复制及关闭后清空', async () => {
  /** 剪贴板替身。 */
  const writeText = vi.fn()
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
  /** 管理页。 */
  const wrapper = await render()
  await wrapper.get('header button').trigger('click')
  await wrapper.get('[role=dialog]').trigger('submit')
  expect(api.create).not.toHaveBeenCalled()
  await wrapper.get('[type=email]').setValue('new@example.org')
  await wrapper.get('label input:not([type])').setValue('新用户')
  await wrapper.get('#new-password').setValue('short')
  await wrapper.get('[role=dialog]').trigger('submit')
  expect(wrapper.text()).toContain('128')
  await wrapper.get('[role=dialog] .directory-actions button').trigger('click')
  /** 本次生成结果。 */
  const value = (wrapper.get('#new-password').element as HTMLInputElement).value
  expect(value).toMatch(/^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)[a-zA-Z0-9]{16}$/)
  await wrapper.get('[role=dialog]').trigger('submit')
  await flushPromises()
  expect(api.create).toHaveBeenCalledWith('new@example.org', '新用户', value, expect.any(AbortSignal))
  expect(wrapper.find('.directory-buttons .button-primary svg.copy-icon-svg').exists()).toBe(true)
  await wrapper.get('.directory-buttons .button-primary').trigger('click')
  expect(writeText).toHaveBeenCalledWith(value)
  await wrapper.get('.directory-buttons button').trigger('click')
  await wrapper.get('header button').trigger('click')
  expect(wrapper.html()).not.toContain(value)
  expect((wrapper.get('#new-password').element as HTMLInputElement).value).toBe('')
  Reflect.deleteProperty(navigator, 'clipboard')
})

it('改名、手填重置密码与停用确认', async () => {
  /** 当前页面。 */
  const wrapper = await render()
  await wrapper.get('td button').trigger('click')
  await wrapper.get('label input').setValue('修改')
  await wrapper.get('[role=dialog]').trigger('submit')
  await flushPromises()
  expect(api.rename).toHaveBeenCalledWith(user.id, '修改', expect.any(AbortSignal))
  await wrapper.findAll('td button')[1].trigger('click')
  await wrapper.get('#new-password').setValue('new-password')
  await wrapper.get('[role=dialog]').trigger('submit')
  await flushPromises()
  expect(wrapper.get('code').text()).toBe('new-password')
  await wrapper.get('.directory-buttons button').trigger('click')
  await wrapper.get('td .danger').trigger('click')
  expect(wrapper.text()).toContain('立即退出')
  expect(api.status).not.toHaveBeenCalled()
  await wrapper.get('[role=dialog]').trigger('submit')
  await flushPromises()
  expect(api.status).toHaveBeenCalledWith(user.id, 'DISABLED', expect.any(AbortSignal))
})

it('加载失败后重试、搜索空态和会话失效', async () => {
  vi.mocked(api.list).mockRejectedValueOnce(new Error())
  /** 失败视图。 */
  const wrapper = await render()
  await wrapper.get('[role=alert] button').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain(user.email)
  vi.mocked(api.list).mockResolvedValueOnce({ ...page, items: [], totalItems: 0, totalPages: 0 })
  await wrapper.get('[type=search]').setValue('无匹配')
  await wrapper.get('.directory-tools').trigger('submit')
  await flushPromises()
  expect(wrapper.text()).toContain('暂无匹配记录')
  await wrapper.get('header button').trigger('click')
  await wrapper.get('#new-password').setValue('test-password')
  useSessionStore().handleExpired()
  await flushPromises()
  expect(wrapper.find('[role=dialog]').exists()).toBe(false)
})

it('分页后提交新筛选，迟到页不覆盖新列表', async () => {
  /** 模拟第二页迟到。 */
  let resolve!: (data: typeof page) => void
  vi.mocked(api.list).mockResolvedValueOnce({ ...page, totalItems: 21, totalPages: 2 })
    .mockImplementationOnce(() => new Promise(done => { resolve = done }))
  /** 当前页面。 */
  const wrapper = await render()
  await wrapper.get('footer button:last-child').trigger('click')
  expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }), expect.any(AbortSignal))
  await wrapper.get('[aria-label="状态筛选"]').setValue('ACTIVE')
  await flushPromises()
  resolve({ ...page, items: [{ ...user, displayName: '过期页' }] })
  await flushPromises()
  expect(wrapper.text()).not.toContain('过期页')
  expect(wrapper.text()).toContain(user.email)
})

it('自己重置后允许复制，关闭时进入会话过期流程', async () => {
  /** 监听全局过期通知。 */
  const expired = vi.fn()
  window.addEventListener('apm:auth-expired', expired, { once: true })
  vi.mocked(api.list).mockResolvedValueOnce({ ...page, items: [{ ...user, id: 'admin', platformAdmin: true }] })
  /** 当前页面。 */
  const wrapper = await render()
  expect(wrapper.find('td .danger').exists()).toBe(false)
  await wrapper.findAll('td button')[1].trigger('click')
  await wrapper.get('#new-password').setValue('updated-password')
  await wrapper.get('[role=dialog]').trigger('submit')
  await flushPromises()
  expect(expired).not.toHaveBeenCalled()
  expect(wrapper.get('code').text()).toBe('updated-password')
  await wrapper.get('.directory-buttons button').trigger('click')
  expect(expired).toHaveBeenCalledOnce()
  expect(wrapper.find('code').exists()).toBe(false)
})
