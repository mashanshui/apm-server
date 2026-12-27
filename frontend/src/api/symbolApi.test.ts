import { beforeEach, describe, expect, it, vi } from 'vitest'
import { symbolApi } from './symbolApi'

describe('symbolApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
  })

  /** 列表筛选使用 URL 编码并支持旧无版本筛选参数。 */
  it('lists symbols with encoded buildId and unversioned filter', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(JSON.stringify({ appId: 'app/a', items: [], nextCursor: null }), { status: 200 }),
    )

    await symbolApi.list('app/a', { buildId: 'release 1', unversioned: true })

    const url = String(fetchMock.mock.calls[0][0])
    expect(url).toContain('/api/v1/apps/app%2Fa/symbols?')
    expect(url).toContain('buildId=release+1')
    expect(url).toContain('unversioned=true')
  })

  /** 版本聚合总览编码筛选参数并校验返回结构。 */
  it('lists symbol versions and validates summary payload', async () => {
    const payload = {
      appId: 'app-1',
      items: [{
        appVersion: '1.1+rc/1',
        hasDefaultMapping: true,
        buildMappingCount: 1,
        mappingCount: 2,
        nativeSoCount: 5,
        nativeAbis: ['arm64-v8a'],
        latestUpdatedAt: '2026-11-14T13:57:00Z',
      }],
      legacyUnversionedCount: 2,
      nextCursor: 'cursor-1',
    }
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(JSON.stringify(payload), { status: 200 }),
    )

    const result = await symbolApi.listVersions('app-1', {
      appVersion: '1.1+rc/1',
      type: 'NATIVE_SO',
      abi: 'arm64-v8a',
      cursor: 'c1',
      limit: 20,
    })

    expect(result).toEqual(payload)
    const url = new URL(String(fetchMock.mock.calls[0][0]), 'http://localhost')
    expect(url.pathname).toBe('/api/v1/apps/app-1/symbol-versions')
    expect(url.searchParams.get('appVersion')).toBe('1.1+rc/1')
    expect(url.searchParams.get('type')).toBe('NATIVE_SO')
    expect(url.searchParams.get('abi')).toBe('arm64-v8a')
    expect(url.searchParams.get('cursor')).toBe('c1')
    expect(url.searchParams.get('limit')).toBe('20')

    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ appId: 'app-1', items: 'bad' }), { status: 200 }))
    await expect(symbolApi.listVersions('app-1')).rejects.toThrow('符号版本列表响应格式不受支持')
  })

  /** 按版本进度接口通过 query 参数传版本号并校验双进度结构。 */
  it('queries combined version progress and rejects invalid shapes', async () => {
    const progress = {
      appVersion: '1.1/beta+2',
      jvm: { state: 'idle', succeededCount: 3, failedCount: 0, updatedAt: null, errorCategory: null },
      native: { crashKind: 'native', state: 'running', publishedCount: 5, failedUnitCount: 1, updatedAt: null, errorCategory: null },
    }
    const fetchMock = vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response(JSON.stringify(progress), { status: 200 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({ appVersion: '1.1', jvm: { state: 'bad' } }), { status: 200 }))

    const result = await symbolApi.versionProgress('app-1', '1.1/beta+2')
    expect(result).toEqual(progress)
    const url = new URL(String(fetchMock.mock.calls[0][0]), 'http://localhost')
    expect(url.pathname).toBe('/api/v1/apps/app-1/symbol-versions/progress')
    expect(url.searchParams.get('appVersion')).toBe('1.1/beta+2')

    await expect(symbolApi.versionProgress('app-1', '1.1')).rejects.toThrow('符号进度响应格式不受支持')
  })

  /** multipart 请求交给浏览器生成边界，不错误设置 JSON Content-Type。 */
  it('uploads mapping as multipart form data', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(JSON.stringify({ symbolId: 'symbol-1' }), { status: 201 }),
    )
    const file = new File(['com.example.App -> a:'], 'mapping.txt', { type: 'text/plain' })

    await symbolApi.upload('app-1', '1', 'release-1', file)

    const options = fetchMock.mock.calls[0][1] as RequestInit
    expect(options.body).toBeInstanceOf(FormData)
    expect((options.body as FormData).get('appVersion')).toBe('1')
    expect((options.body as FormData).get('buildId')).toBe('release-1')
    expect((options.body as FormData).get('file')).toBe(file)
    expect(new Headers(options.headers).has('Content-Type')).toBe(false)
  })

  /** 默认登记只带版本，SO 全批确认不带应用构建。 */
  it('keeps optional mapping build separate from native ELF identity', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response('{}', { status: 200 }))
    const file = new File(['fixture'], 'symbols.zip')
    await symbolApi.upload('app-1', '2.0', null, file)
    const mapping = fetchMock.mock.calls[0][1]?.body as FormData
    expect(mapping.get('appVersion')).toBe('2.0')
    expect(mapping.has('buildId')).toBe(false)
    const expected = [{ abi: 'arm64-v8a', elfBuildId: 'aabb', symbolId: null, revision: null }]
    await symbolApi.uploadNative('app-1', '2.0', file, { abi: 'arm64-v8a', elfBuildId: 'aabb' }, expected)
    const native = fetchMock.mock.calls[1][1]?.body as FormData
    expect(native.has('buildId')).toBe(false)
    expect(native.get('targetAbi')).toBe('arm64-v8a')
    expect(native.get('targetElfBuildId')).toBe('aabb')
    expect(JSON.parse(String(native.get('expectedEntries')))).toEqual(expected)
  })

  /** 列表响应同时兼容 WEB 有上传者与 BUILD_PLUGIN 空上传者记录。 */
  it('preserves WEB and BUILD_PLUGIN uploadSource metadata from symbol list API', async () => {
    const page = {
      appId: 'app-1',
      items: [
        {
          symbolId: 's-build',
          appId: 'app-1',
          type: 'MAPPING',
          appVersion: '2.0.0',
          mappingScope: 'build',
          buildId: '2.0.0-1-abc',
          abi: null,
          elfBuildId: null,
          hasFunctionSymbols: null,
          hasDebugInfo: null,
          hasDebugLine: null,
          revision: 1,
          originalFilename: 'mapping.txt',
          sizeBytes: 256,
          sha256: 'a'.repeat(64),
          uploadedBy: null,
          uploadSource: 'BUILD_PLUGIN',
          uploadedAt: '2026-12-26T00:00:00Z',
          updatedAt: '2026-12-26T00:00:00Z',
        },
        {
          symbolId: 's-web',
          appId: 'app-1',
          type: 'MAPPING',
          appVersion: '2.0.0',
          mappingScope: 'default',
          buildId: null,
          abi: null,
          elfBuildId: null,
          hasFunctionSymbols: null,
          hasDebugInfo: null,
          hasDebugLine: null,
          revision: 2,
          originalFilename: 'mapping.txt',
          sizeBytes: 512,
          sha256: 'b'.repeat(64),
          uploadedBy: 'user-1',
          uploadSource: 'WEB',
          uploadedAt: '2026-12-26T00:00:00Z',
          updatedAt: '2026-12-26T00:00:00Z',
        },
      ],
      nextCursor: null,
    }
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(JSON.stringify(page), { status: 200 }),
    )

    const result = await symbolApi.list('app-1', { appVersion: '2.0.0' })
    expect(result.items[0].uploadSource).toBe('BUILD_PLUGIN')
    expect(result.items[0].uploadedBy).toBeNull()
    expect(result.items[1].uploadSource).toBe('WEB')
    expect(result.items[1].uploadedBy).toBe('user-1')
  })
})
