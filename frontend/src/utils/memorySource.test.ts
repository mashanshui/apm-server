import { afterEach, describe, expect, it } from 'vitest'
import { clearMemorySources, readMemorySource, saveMemorySource } from './memorySource'

/** 两个独立的模拟设备筛选。 */
const original = 'a'.repeat(64)
const changed = 'b'.repeat(64)

describe('泄漏排行的设备筛选来源', () => {
  afterEach(() => clearMemorySources())

  it('默认选中报告后复用现有筛选，刷新无需内存副本', () => {
    /** 排行页传入的完整条件。 */
    const query = { anonymousDeviceId: original, page: '3', sort: 'affectedDevices' }
    /** 不含设备值的返回参数。 */
    const entry = saveMemorySource(query, 'app')
    expect(entry).not.toContain(original)
    clearMemorySources()
    expect(readMemorySource({ ...query, entry }, 'app').filters).toEqual(query)
  })

  it('详情改查其他设备或清空条件时只在同应用内恢复原筛选', () => {
    /** 来源条件与详情条件不同，不能把新设备带回原排行。 */
    /** 不含设备值的返回参数。 */
    const entry = saveMemorySource({ anonymousDeviceId: original }, 'app', changed)
    expect(entry).not.toContain(original)
    expect(entry).not.toContain(changed)
    expect(readMemorySource({ entry, anonymousDeviceId: changed }, 'app').filters.anonymousDeviceId).toBe(original)
    expect(readMemorySource({ entry }, 'app').filters.anonymousDeviceId).toBe(original)
    expect(readMemorySource({ entry }, 'other').filters.anonymousDeviceId).toBeUndefined()
    clearMemorySources()
    expect(readMemorySource({ entry, anonymousDeviceId: changed }, 'app')).toEqual({ filters: {}, deviceExpired: true })
  })

  it('原列表未限制设备时不带回详情新增的条件，也不信任嵌入的身份', () => {
    /** 不含设备值的返回参数。 */
    const entry = saveMemorySource({}, 'app', changed)
    expect(readMemorySource({ entry, anonymousDeviceId: changed }, 'app').filters).toEqual({})
    expect(readMemorySource({ entry: JSON.stringify({ anonymousDeviceId: original }) }, 'app').filters).toEqual({})
  })
})
