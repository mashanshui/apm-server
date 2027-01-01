const apiBaseUrl = import.meta.env.VITE_API_BASE_URL ?? ''

export interface ApiErrorOptions {
  status: number
  code?: string
  message: string
  retryable?: boolean
  details?: unknown
}

export class ApiError extends Error {
  readonly status: number
  readonly code: string | null
  readonly retryable: boolean
  readonly details: unknown

  constructor(options: ApiErrorOptions) {
    super(options.message)
    this.name = 'ApiError'
    this.status = options.status
    this.code = options.code ?? null
    this.retryable = options.retryable ?? (options.status >= 500 || options.status === 408)
    this.details = options.details ?? null
  }
}

function csrfToken(): string | null {
  const token = document.cookie
    .split('; ')
    .find((cookie) => cookie.startsWith('XSRF-TOKEN='))
    ?.slice('XSRF-TOKEN='.length)
  return token ? decodeURIComponent(token) : null
}

function isStateChanging(method: string): boolean {
  return !['GET', 'HEAD', 'OPTIONS'].includes(method.toUpperCase())
}

async function readError(response: Response): Promise<ApiError> {
  let payload: { code?: string; message?: string; errors?: unknown[] } | null = null
  try {
    payload = await response.json() as { code?: string; message?: string }
  } catch {
    payload = null
  }
  const fallbackMessage = response.status === 404
    ? '资源不存在或当前账号无权访问'
    : response.status === 401
      ? '登录状态已失效，请重新登录'
      : `请求失败（HTTP ${response.status}）`
  return new ApiError({
    status: response.status,
    code: payload?.code,
    message: payload?.message || fallbackMessage,
    details: payload?.errors,
  })
}

export interface RequestOptions extends RequestInit {
  skipAuthExpiry?: boolean
}

/** 二进制下载响应载体。 */
export interface BlobResponse {
  /** 响应体二进制内容。 */
  blob: Blob
  /** 从 Content-Disposition 解析出的建议文件名，缺失时为 null。 */
  fileName: string | null
}

/**
 * 从 HTTP Content-Disposition 响应头解析附件文件名，优先支持 RFC 5987 UTF-8 编码格式。
 *
 * @param headerValue 原始 Content-Disposition 响应头
 * @returns 解析得到的文件名，无法识别时返回 null
 */
export function parseContentDispositionFileName(headerValue: string | null): string | null {
  if (!headerValue) {
    return null
  }
  /** RFC 5987 编码文件名匹配结果。 */
  const utf8Match = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(headerValue)
  if (utf8Match?.[1]) {
    try {
      /** 解码后的安全文件名。 */
      const decoded = decodeURIComponent(utf8Match[1].trim())
      if (decoded) return decoded
    } catch {
      // 编码异常时回退到普通 filename 参数解析。
    }
  }
  /** 常规带引号或不带引号的 filename 参数匹配结果。 */
  const plainMatch = /filename\s*=\s*(?:"([^"]+)"|([^;\s]+))/i.exec(headerValue)
  /** 提取到的候选文件名。 */
  const candidate = (plainMatch?.[1] ?? plainMatch?.[2] ?? '').trim()
  return candidate || null
}

/**
 * 发起带 Session Cookie 与统一错误处理的二进制文件下载请求。
 *
 * @param path 接口路径（相对 apiBaseUrl）
 * @param options 可选 fetch 参数与认证失效控制开关
 * @returns 下载得到的二进制内容与建议文件名
 */
export async function requestBlob(path: string, options: RequestOptions = {}): Promise<BlobResponse> {
  /** 规范化后的 HTTP 方法名。 */
  const method = String(options.method ?? 'GET').toUpperCase()
  /** 合并后的请求头。 */
  const headers = new Headers(options.headers)
  if (isStateChanging(method)) {
    /** 状态变更请求附带 CSRF 令牌。 */
    const token = csrfToken()
    if (token) {
      headers.set('X-XSRF-TOKEN', token)
    }
  }

  /** 底层 fetch 响应对象。 */
  let response: Response
  try {
    response = await fetch(`${apiBaseUrl}${path}`, {
      ...options,
      method,
      headers,
      credentials: 'include',
    })
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw error
    }
    console.warn('[http] 二进制下载网络异常', { path })
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      message: '无法连接服务，请检查后端是否已启动',
      retryable: true,
    })
  }

  if (!response.ok) {
    /** 结构化错误响应。 */
    const error = await readError(response)
    if (error.status === 401 && !options.skipAuthExpiry && !options.signal?.aborted) {
      window.dispatchEvent(new CustomEvent('apm:auth-expired'))
    }
    console.warn('[http] 二进制下载请求失败', { path, status: error.status, code: error.code })
    throw error
  }

  /** 响应体二进制 Blob。 */
  const blob = await response.blob()
  /** 服务端下发的附件文件名。 */
  const fileName = parseContentDispositionFileName(response.headers.get('Content-Disposition'))
  console.info('[http] 二进制下载请求成功', { path, fileName, size: blob.size })
  return { blob, fileName }
}

export async function requestJson<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const method = String(options.method ?? 'GET').toUpperCase()
  const headers = new Headers(options.headers)
  headers.set('Accept', 'application/json')
  if (options.body && !(options.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  if (isStateChanging(method)) {
    const token = csrfToken()
    if (token) {
      headers.set('X-XSRF-TOKEN', token)
    }
  }

  let response: Response
  try {
    response = await fetch(`${apiBaseUrl}${path}`, {
      ...options,
      method,
      headers,
      credentials: 'include',
    })
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw error
    }
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      message: '无法连接服务，请检查后端是否已启动',
      retryable: true,
    })
  }

  if (!response.ok) {
    const error = await readError(response)
    // 读取错误体期间请求也可能被取消，旧响应不能使新会话失效。
    if (error.status === 401 && !options.skipAuthExpiry && !options.signal?.aborted) {
      window.dispatchEvent(new CustomEvent('apm:auth-expired'))
    }
    // 仅分析读取的应用级失权需要撤销整页。事件缺失、管理操作和已取消的旧查询不影响当前页面。
    const analysis = path.match(/^\/api\/v1\/apps\/([^/]+)\/(?:crashes|anrs|janks|jank-metrics|memory-metrics|memory-leaks|user-analysis)\//)
    if (analysis && !options.signal?.aborted && (error.code === 'APP_NOT_FOUND' || error.status === 403 && error.code === 'FORBIDDEN')) {
      window.dispatchEvent(new CustomEvent('apm:analysis-denied', { detail: analysis[1] }))
    }
    throw error
  }
  if (response.status === 204) {
    return undefined as T
  }
  try {
    return await response.json() as T
  } catch {
    throw new ApiError({ status: response.status, code: 'INVALID_RESPONSE', message: '服务端返回的数据格式无法识别' })
  }
}

export function pathSegment(value: string): string {
  return encodeURIComponent(value)
}

export function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.message
  }
  if (isAbortError(error)) {
    return '请求已取消'
  }
  return '请求失败，请稍后重试'
}
