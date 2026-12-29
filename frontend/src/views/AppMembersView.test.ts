import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { reactive } from 'vue'
import { appMemberApi as api } from '../api/appMemberApi'
import { appApi } from '../api/appApi'
import { ApiError } from '../api/http'
import { useSessionStore } from '../stores/session'
import type { AppRole } from '../types/app'
import type { AppMember } from '../types/appMember'
import AppMembersView from './AppMembersView.vue'

/** 可切换应用的路由。 */
const route = reactive({ params: { appId: 'first' } })
vi.mock('vue-router', () => ({ useRoute: () => route }))
vi.mock('../api/appApi', () => ({ appApi: { get: vi.fn() } }))
vi.mock('../api/appMemberApi', () => ({
  appMemberApi: { list: vi.fn(), add: vi.fn(), change: vi.fn(), remove: vi.fn() },
}))
enableAutoUnmount(afterEach)

/** 四类角色及另一名管理员。 */
const roles: AppRole[] = ['OWNER', 'ADMIN', 'DEVELOPER', 'VIEWER', 'ADMIN']
/** 管理列表样本。 */
const items: AppMember[] = roles.map((role, index) => ({
  role, userId: String(index), email: index + '@example.org', displayName: '成员' + index,
  status: index === 3 ? 'DISABLED' : 'ACTIVE', joinedAt: '2026-01-01',
}))
/** 完整第一页。 */
const page = { items, page: 1, size: 20, totalItems: 5, totalPages: 1 }

beforeEach(() => {
  setActivePinia(createPinia())
  route.params.appId = 'first'
  vi.resetAllMocks()
  vi.mocked(api.list).mockResolvedValue(page)
})

/** 使用真实状态仓库，模拟应用详情和列表。 */
async function render(role: AppRole) {
  useSessionStore().user = { id: String(roles.indexOf(role)), displayName: '我', email: 'me@example.org', platformAdmin: false }
  vi.mocked(appApi.get).mockImplementation(async appId => ({
    appId, role, name: appId, description: null, packageName: 'test.demo', createdAt: '', updatedAt: '',
  }))
  /** 挂载视图。 */
  const wrapper = mount(AppMembersView, { global: { stubs: {
    AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
  } } })
  await flushPromises()
  return wrapper
}

it.each(['DEVELOPER', 'VIEWER'] as const)('%s 仅查看，包含停用账号', async role => {
  /** 只读视图。 */
  const wrapper = await render(role)
  expect(wrapper.text()).toContain('仅可查看')
  expect(wrapper.get('tbody').text()).toContain('已停用')
  expect(wrapper.find('.directory-add').exists()).toBe(false)
  expect(wrapper.find('td button').exists()).toBe(false)
  expect(wrapper.find('td select').exists()).toBe(false)
})

it('管理员只能管理低层级角色，修改与移除均使用目标身份', async () => {
  /** 管理员视图。 */
  const wrapper = await render('ADMIN')
  expect(wrapper.findAll('.directory-add option').map(o => o.text())).toEqual(['开发者', '查看者'])
  expect(wrapper.findAll('td select')).toHaveLength(2)
  await wrapper.get('td select').setValue('VIEWER')
  await flushPromises()
  expect(api.change).toHaveBeenCalledWith('first', '2', 'VIEWER', expect.any(AbortSignal))
  await wrapper.get('td button.danger').trigger('click')
  expect(api.remove).not.toHaveBeenCalled()
  await wrapper.get('.button-danger').trigger('click')
  expect(api.remove).toHaveBeenCalledWith('first', '2', expect.any(AbortSignal))
})

it('所有者不能修改自己，按精确邮箱添加并反馈失败', async () => {
  /** 所有者视图。 */
  const wrapper = await render('OWNER')
  expect(wrapper.findAll('.directory-add option')).toHaveLength(4)
  expect(wrapper.get('tbody tr').find('button').exists()).toBe(false)
  expect(wrapper.findAll('td select')).toHaveLength(4)
  vi.mocked(api.add).mockRejectedValueOnce(new ApiError({ status: 404, code: 'USER_NOT_FOUND', message: '用户不存在' }))
  await wrapper.get('[inputmode=email]').setValue('用户@example.org')
  // 与平台创建账号的邮箱输入范围保持一致。
  expect((wrapper.get('[inputmode=email]').element as HTMLInputElement).checkValidity()).toBe(true)
  await wrapper.get('.directory-add').trigger('submit')
  await flushPromises()
  expect(wrapper.text()).toContain('用户不存在')
  await wrapper.get('.directory-add select').setValue('ADMIN')
  await wrapper.get('.directory-add').trigger('submit')
  await flushPromises()
  expect(api.add).toHaveBeenLastCalledWith('first', '用户@example.org', 'ADMIN', expect.any(AbortSignal))
  expect((wrapper.get('[inputmode=email]').element as HTMLInputElement).value).toBe('')
})

it('切换应用清空草稿与筛选，丢弃旧列表', async () => {
  /** 延迟旧应用搜索响应。 */
  let resolve!: (data: typeof page) => void
  /** 当前视图。 */
  const wrapper = await render('OWNER')
  vi.mocked(api.list).mockImplementationOnce(() => new Promise(done => { resolve = done }))
  await wrapper.get('[inputmode=email]').setValue('draft@example.org')
  await wrapper.get('[type=search]').setValue('旧应用')
  await wrapper.get('.directory-tools').trigger('submit')
  vi.mocked(api.list).mockResolvedValueOnce({ ...page, items: [], totalItems: 0, totalPages: 0 })
  route.params.appId = 'second'
  await flushPromises()
  resolve(page)
  await flushPromises()
  expect(api.list).toHaveBeenLastCalledWith('second', { query: '', status: '', role: '', page: 1 }, expect.any(AbortSignal))
  expect(wrapper.text()).toContain('暂无匹配记录')
  expect(wrapper.text()).not.toContain('0@example.org')
  expect((wrapper.get('[inputmode=email]').element as HTMLInputElement).value).toBe('')
  expect((wrapper.get('[type=search]').element as HTMLInputElement).value).toBe('')
})
