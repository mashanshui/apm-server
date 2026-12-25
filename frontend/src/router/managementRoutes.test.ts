import { expect, it } from 'vitest'
import router from './index'

/** 两页都要求登录，只有成员页属于应用。 */
it('区分平台与应用管理路由', () => {
  expect(router.resolve('/users')).toMatchObject({ name: 'platform-users', meta: { requiresAuth: true } })
  expect(router.resolve('/apps/example/members')).toMatchObject({
    name: 'app-members', meta: { requiresAuth: true, appContext: true },
  })
})
