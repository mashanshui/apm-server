import { expect, it } from 'vitest'
import { parseQuery, stringifyQuery } from 'vue-router'
import { parseVersionOrigin, versionOrigin } from './versionReturn'

/** 包含 URL 特殊字符的异期对比。 */
const pair = {base:'B + 1',target:'T & #2',baseFrom:'100',baseTo:'200',targetFrom:'200',targetTo:'300'}
it('只还原已提交的对比、趋势、筛选、排序和分页', () => {
  /** 模拟浏览器编码及刷新。 */
  const query = {...pair,lp:'3',ip:'2',category:'regression',module:'jvm',tracking:'unhandled',is:'events',io:'desc',trend:'coverage'}
  const source = parseQuery(stringifyQuery(versionOrigin({...query,ts:'草稿',redirect:'//other'})))
  expect(source.v_base).toBe(pair.base)
  expect(parseVersionOrigin({...source,v_appId:'b',v_path:'//other'},'a')).toEqual({name:'versions',params:{appId:'a'},query})
})
it('忽略非法条件，缺少完整窗口时不生成返回地址', () => {
  /** 伪造来源。 */
  const source = versionOrigin(pair)
  expect(parseVersionOrigin({...source,v_ip:'501',v_module:['anr'],v_tracking:'bad',v_end:'2026-02-31'},'a')?.query).toEqual(pair)
  for (const key of ['source','v_base','v_target','v_baseFrom','v_baseTo','v_targetFrom','v_targetTo']) {
    expect(parseVersionOrigin({...source,[key]:null},'a')).toBeNull()
  }
  expect(versionOrigin({...pair,targetTo:'190'})).toEqual({})
})
