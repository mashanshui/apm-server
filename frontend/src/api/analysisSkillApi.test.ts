import { afterEach, describe, expect, it, vi } from 'vitest'
import { analysisApi } from './analysisApi'
import { parseContentDispositionFileName } from './http'

describe('analysisApi.downloadCrashAnalyzeSkill', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('parses filename from Content-Disposition header', () => {
    expect(parseContentDispositionFileName('attachment; filename="apm-crash-analyze-0.6.0.zip"'))
      .toBe('apm-crash-analyze-0.6.0.zip')
    expect(parseContentDispositionFileName("attachment; filename*=UTF-8''apm-crash-analyze-0.6.0.zip"))
      .toBe('apm-crash-analyze-0.6.0.zip')
    expect(parseContentDispositionFileName(null)).toBeNull()
  })

  it('downloads zip blob with credentials and no-store cache and encodes platformUrl', async () => {
    /** 模拟返回带附件名的二进制响应。 */
    const zipBytes = new Uint8Array([0x50, 0x4b, 0x03, 0x04])
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(zipBytes, {
        status: 200,
        headers: {
          'Content-Type': 'application/zip',
          'Content-Disposition': 'attachment; filename="apm-crash-analyze-0.6.0.zip"',
        },
      }),
    )

    const result = await analysisApi.downloadCrashAnalyzeSkill('http://127.0.0.1:8080/console')

    expect(fetchSpy).toHaveBeenCalledWith(
      '/api/v1/agent-skills/apm-crash-analyze/download?platformUrl=http%3A%2F%2F127.0.0.1%3A8080%2Fconsole',
      expect.objectContaining({
        method: 'GET',
        credentials: 'include',
        cache: 'no-store',
      }),
    )
    expect(result.fileName).toBe('apm-crash-analyze-0.6.0.zip')
    expect(result.blob.size).toBe(4)
  })

  it('falls back to default filename when Content-Disposition is missing', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(new Uint8Array([0x50, 0x4b]), { status: 200 }),
    )

    const result = await analysisApi.downloadCrashAnalyzeSkill('')
    expect(result.fileName).toBe('apm-crash-analyze.zip')
  })

  it('dispatches auth-expired on 401 and surfaces backend error messages on 400', async () => {
    /** 记录是否触发全局登录态失效事件。 */
    const expiredHandler = vi.fn()
    window.addEventListener('apm:auth-expired', expiredHandler)
    try {
      vi.spyOn(globalThis, 'fetch')
        .mockResolvedValueOnce(Response.json({ code: 'AUTH_REQUIRED', message: '请先登录' }, { status: 401 }))
        .mockResolvedValueOnce(Response.json({ code: 'INVALID_PLATFORM_URL', message: 'platformUrl 主机与当前访问站点不一致' }, { status: 400 }))

      await expect(analysisApi.downloadCrashAnalyzeSkill('http://127.0.0.1:8080')).rejects.toMatchObject({
        status: 401,
        code: 'AUTH_REQUIRED',
        message: '请先登录',
      })
      expect(expiredHandler).toHaveBeenCalledTimes(1)

      await expect(analysisApi.downloadCrashAnalyzeSkill('https://evil.example.com')).rejects.toMatchObject({
        status: 400,
        code: 'INVALID_PLATFORM_URL',
        message: 'platformUrl 主机与当前访问站点不一致',
      })
    } finally {
      window.removeEventListener('apm:auth-expired', expiredHandler)
    }
  })
})
