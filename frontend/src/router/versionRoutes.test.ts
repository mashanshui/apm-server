import {expect,it,vi} from 'vitest'
import router from './index'

/** 关闭入口时即使用户持有旧地址，也只能进入该应用的总览。 */
it('版本路由受保护，关闭后回到原应用总览',()=>{
  /** 深链。 */
  const to={...router.resolve('/apps/example/versions?target=T'),name:'versions'}
  expect(to.meta).toMatchObject({requiresAuth:true,appContext:true})
  /** 单个路由守卫。 */
  const guard=to.matched[0].beforeEnter
  if (typeof guard!=='function') throw new Error('缺少版本分析路由守卫')
  try {
    vi.stubEnv('VITE_VERSION_ANALYSIS','false')
    expect(guard.call(undefined,to,to,vi.fn())).toEqual({name:'health-overview',params:{appId:'example'}})
    vi.stubEnv('VITE_VERSION_ANALYSIS','true')
    expect(guard.call(undefined,to,to,vi.fn())).toBe(true)
  } finally {
    vi.unstubAllEnvs()
  }
})
