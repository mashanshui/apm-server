import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import type { MemoryLeakReportDetail } from '../types/memoryLeak'
import MemoryComparison from './MemoryComparison.vue'

/** 目标刻意放在第二条路径，首差位于折叠区。 */
function sample(eventId: string, count = 8): MemoryLeakReportDetail {
  const path = Array.from({length:count}, (_,index)=>({reference:'node'+index,referenceType:'instance'}))
  return {eventId,occurredAt:'2026-12-20T00:00:00Z',appVersion:'1',deviceModel:'test',packageName:'demo',
    paths:[{signature:'other',path:[]},{signature:'target',path,gcRoot:'Root',leakReason:'Activity',instanceCount:1}]} as MemoryLeakReportDetail
}
describe('同组路径首差',()=>{
  it('根、原因和折叠节点按字段比较，空声明类一致',()=>{
    const current=sample('a')
    const other=sample('b')
    other.paths[1].gcRoot='Thread'
    other.paths[1].leakReason='Retained'
    other.paths[1].path[0].declaredClass=null
    other.paths[1].path[2].reference='changed'
    const view=mount(MemoryComparison,{props:{current,other,signature:'target'}})
    expect(view.text()).toContain('GC Root 不同')
    expect(view.text()).toContain('原因不同')
    expect(view.text()).toContain('第 3 个节点')
    expect(view.findAll('.difference')).toHaveLength(2)
    expect(view.text()).toContain('changed')
    expect(view.findAll('.comparison-event-id.truncated-id').map((el) => el.text())).toEqual(['a', 'b'])
    expect(view.findAll('.comparison-event-row .copy-icon-button')).toHaveLength(2)
  })
  it('标出额外节点的位置与长度差',()=>{
    const view=mount(MemoryComparison,{props:{current:sample('a'),other:sample('b',9),signature:'target'}})
    expect(view.text()).toContain('路径长度不同')
    expect(view.text()).toContain('第 9 个节点')
    expect(view.text()).toContain('额外节点')
  })
})
