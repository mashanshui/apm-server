import { onScopeDispose, ref, shallowRef } from 'vue'
import { CrashApiError, errorMessage, isAbortError } from '../api/crashApi'

/** 共用服务端游标，按问题指纹或事件 ID 去重，保留接口顺序。 */
export function useCrashPage<T>(
  fetchPage: (signal: AbortSignal, cursor?: string) => Promise<{ rows: T[]; nextCursor: string | null }>,
  identity: (row: T) => string,
) {
  /** 已加载的有序记录。 */
  const rows = shallowRef<T[]>([])
  /** 下一批游标。 */
  const nextCursor = ref<string | null>(null)
  /** 当前请求状态。 */
  const loading = ref(false)
  /** 可展示的错误。 */
  const error = ref<string | null>(null)
  /** 失效的游标不可重试。 */
  const cursorInvalid = ref(false)
  /** 当前查询的生命周期。 */
  let controller: AbortController | undefined

  /** 离开页面或切换查询后丢弃在途结果。 */
  function clear() {
    controller?.abort()
    rows.value = []
    nextCursor.value = null
    error.value = null
    cursorInvalid.value = false
    loading.value = false
  }

  /** 请求首批或追加下一批，不并发使用同一游标。 */
  async function load(append = false) {
    if (append && (!nextCursor.value || loading.value || cursorInvalid.value)) return
    if (!append) clear()
    controller = new AbortController()
    /** 使用局部信号隔离迟到响应。 */
    const { signal } = controller
    error.value = null
    loading.value = true
    try {
      /** 接口原始分页。 */
      const page = await fetchPage(signal, nextCursor.value ?? undefined)
      if (signal.aborted) return
      /** 跨页和页内都按唯一身份去重。 */
      const seen = new Set(rows.value.map(identity))
      rows.value = rows.value.concat(page.rows.filter(row => {
        /** 当前行的唯一标识。 */
        const id = identity(row)
        if (seen.has(id)) return false
        seen.add(id)
        return true
      }))
      nextCursor.value = page.nextCursor
      console.debug('[CrashPage] 加载完成', { append, count: rows.value.length })
    } catch (cause) {
      if (signal.aborted || isAbortError(cause)) return
      error.value = errorMessage(cause)
      cursorInvalid.value = cause instanceof CrashApiError && cause.code === 'INVALID_CURSOR'
      console.warn('[CrashPage] 加载失败', { append, cursorInvalid: cursorInvalid.value })
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }

  onScopeDispose(clear)
  return { rows, nextCursor, loading, error, cursorInvalid, load, clear }
}
