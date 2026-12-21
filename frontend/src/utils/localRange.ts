import { ref } from 'vue'
import { toDateTimeLocal } from './format'

/** 界面草稿或已提交的两个时间端点。 */
interface Range {
  /** 含起点。 */
  from: string
  /** 不含终点。 */
  to: string
}

/** 将瞬时值转成不带时区的本地毫秒输入。 */
export function localMillis(iso: string) {
  /** 每个端点单独计算偏移，允许跨越夏令时。 */
  const date = new Date(iso)
  return Number.isFinite(date.getTime())
    ? new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, -1)
    : ''
}

/** 按墙上时间比较，兼容浏览器省略零秒及尾零。拒绝跳时中不存在的输入。 */
export function localBoundary(input: string, original: string, precise = false) {
  /** 本地字段仅借用 UTC 数值比较，避免回拨时误选第一次。 */
  const wall = Date.parse(input + 'Z')
  if (!Number.isFinite(wall)) return ''
  if (wall === Date.parse((precise ? localMillis(original) : toDateTimeLocal(original)) + 'Z')) return original
  /** 已编辑的端点才使用浏览器的本地偏移。 */
  const instant = new Date(input).toISOString()
  return Date.parse(localMillis(instant) + 'Z') === wall ? instant : ''
}

/** 在提交前校验独立端点，失败时保留原草稿。 */
export function useLocalRange(days = 31, precise = false) {
  /** 当前表单校验提示。 */
  const rangeError = ref('')
  /** 返回合法绝对区间，定位到第一个无效输入。 */
  function readRange(draft: Range, original: Range, form?: HTMLFormElement | null) {
    /** 含起点。 */
    const from = localBoundary(draft.from, original.from, precise)
    /** 不含终点。 */
    const to = localBoundary(draft.to, original.to, precise)
    /** 按绝对时长校验，跨夏令时仍遵守接口限制。 */
    const span = Date.parse(to) - Date.parse(from)
    rangeError.value = !from || !to ? '请输入存在的本地时间，请检查夏令时切换。'
      : span > 0 && span <= days * 86400000 ? '' : `开始时间须早于结束时间，最长 ${days} 天`
    if (!rangeError.value) return { from, to }
    form?.querySelectorAll<HTMLInputElement>('input[type=datetime-local]')[from ? 1 : 0]?.focus()
    return null
  }
  return { rangeError, readRange }
}
