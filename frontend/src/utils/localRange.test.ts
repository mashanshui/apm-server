import { expect, it } from 'vitest'
import { localBoundary, localMillis, useLocalRange } from './localRange'
import { toDateTimeLocal } from './format'

/** 两个时区分别运行，覆盖跨日、回拨的第二个同名时刻和毫秒。 */
it('未编辑的端点保留原瞬时值，另一端按本地时间转换', () => {
  /** 洛杉矶回拨后 01:30。 */
  const from = '2026-11-01T09:30:00.120Z'
  expect(localBoundary(localMillis(from).replace(/0$/, ''), from, true)).toBe(from)
  expect(localBoundary(toDateTimeLocal(from), from)).toBe(from)
  /** 跨日编辑。 */
  const to = '2026-11-02T00:05:02.005'
  expect(localBoundary(to, from, true)).toBe(new Date(to).toISOString())
  if (Intl.DateTimeFormat().resolvedOptions().timeZone === 'America/Los_Angeles') {
    expect(localBoundary('2026-03-08T02:30', from)).toBe('')
  }
})

/** 以绝对时间校验不同页面的上限。 */
it('ANR 限制 30 天，其他页面允许 31 天', () => {
  /** 31 天固定窗口。 */
  const range = { from: '2026-01-01T00:00:00Z', to: '2026-02-01T00:00:00Z' }
  /** 浏览器本地草稿。 */
  const draft = { from: toDateTimeLocal(range.from), to: toDateTimeLocal(range.to) }
  expect(useLocalRange(30).readRange(draft, range)).toBeNull()
  expect(useLocalRange().readRange(draft, range)).toEqual(range)
})
