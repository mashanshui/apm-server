import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import SymbolUploadDialog from './SymbolUploadDialog.vue'
import { ApiError } from '../api/http'
import { symbolApi } from '../api/symbolApi'

vi.mock('../api/symbolApi', () => ({
  symbolApi: {
    upload: vi.fn(),
    uploadNative: vi.fn(),
    replace: vi.fn(),
  },
}))

const mockedSymbolApi = vi.mocked(symbolApi)

const conflictSymbol = {
  symbolId: 'symbol-1',
  appId: 'app-1',
  type: 'MAPPING' as const,
  appVersion: '1.1',
  mappingScope: 'build' as const,
  abi: null,
  elfBuildId: null,
  hasFunctionSymbols: null,
  hasDebugInfo: null,
  hasDebugLine: null,
  buildId: 'release-1',
  revision: 2,
  originalFilename: 'mapping.txt',
  sizeBytes: 24,
  sha256: 'a'.repeat(64),
  uploadedBy: 'user-1',
  uploadedAt: '2026-11-14T00:00:00Z',
  updatedAt: '2026-11-14T00:00:00Z',
}

/** 构造在 jsdom 中支持 arrayBuffer 的测试文件。 */
function createFile(content: string, filename: string, type = 'text/plain') {
  const file = new File([content], filename, { type })
  Object.defineProperty(file, 'arrayBuffer', {
    configurable: true,
    value: vi.fn().mockResolvedValue(new TextEncoder().encode(content).buffer),
  })
  return file
}

describe('SymbolUploadDialog', () => {
  afterEach(() => { vi.restoreAllMocks() })
  beforeEach(() => {
    Object.defineProperty(HTMLDialogElement.prototype, 'showModal', {
      configurable: true,
      value: function (this: HTMLDialogElement) { this.setAttribute('open', '') },
    })
    Object.defineProperty(HTMLDialogElement.prototype, 'close', {
      configurable: true,
      value: function (this: HTMLDialogElement) { this.removeAttribute('open') },
    })
    vi.resetAllMocks()
    mockedSymbolApi.upload.mockResolvedValue(conflictSymbol)
    mockedSymbolApi.replace.mockResolvedValue({ ...conflictSymbol, revision: 3 })
    mockedSymbolApi.uploadNative.mockResolvedValue({ items: [], createdCount: 2, replacedCount: 0, unchangedCount: 0 })
  })

  /** mapping 冲突时展示新旧摘要并在管理员确认后执行条件替换。 */
  it('requires confirmation and sha256 verification before replacing mapping', async () => {
    mockedSymbolApi.upload.mockRejectedValue(new ApiError({
      status: 409,
      code: 'SYMBOL_CONFLICT',
      message: 'mapping 已存在',
      details: [conflictSymbol],
    }))
    Object.defineProperty(window.crypto, 'subtle', {
      configurable: true,
      value: { digest: vi.fn().mockResolvedValue(new Uint8Array(32).buffer) },
    })
    const wrapper = mount(SymbolUploadDialog, {
      props: { open: true, appId: 'app-1', canEdit: true, initialType: 'MAPPING', initialAppVersion: '1.1', initialBuildId: 'release-1' },
    })
    await flushPromises()
    const file = createFile('new mapping', 'mapping.txt')
    const input = wrapper.get('#symbol-file').element as HTMLInputElement
    Object.defineProperty(input, 'files', { configurable: true, value: [file] })
    await wrapper.get('#symbol-file').trigger('change')
    await wrapper.get('.symbol-upload-form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('当前 SHA-256')
    expect(wrapper.text()).toContain('00'.repeat(32))
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    await wrapper.get('.symbol-conflict-panel .button-primary').trigger('click')
    await flushPromises()

    expect(mockedSymbolApi.replace).toHaveBeenCalledWith('app-1', 'symbol-1', 2, file, expect.any(AbortSignal))
    expect(wrapper.emitted('uploaded')?.[0]?.[0]).toMatchObject({ type: 'MAPPING', appVersion: '1.1' })
  })

  /** 摘要计算失败时，即便绕开按钮禁用状态也不能提交替换。 */
  it('无法计算新文件 SHA-256 时阻止替换', async () => {
    mockedSymbolApi.upload.mockRejectedValueOnce(new ApiError({
      status: 409, code: 'SYMBOL_CONFLICT', message: 'mapping 已存在', details: [conflictSymbol],
    }))
    /** 模拟文件读取失败。 */
    const file = createFile('new mapping', 'mapping.txt')
    vi.mocked(file.arrayBuffer).mockRejectedValueOnce(new Error('读取失败'))
    /** 管理员冲突弹窗。 */
    const wrapper = mount(SymbolUploadDialog, {
      props: { open: true, appId: 'app-1', canEdit: true, initialAppVersion: '1.1', initialBuildId: 'release-1' },
    })
    Object.defineProperty(wrapper.get('#symbol-file').element, 'files', { configurable: true, value: [file] })
    await wrapper.get('#symbol-file').trigger('change')
    await wrapper.get('.symbol-upload-form').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('计算失败，已阻止替换')
    expect(wrapper.text()).not.toContain('正在计算')
    /** 强制派发点击，单独验证方法内保护。 */
    const button = wrapper.get('.symbol-conflict-panel .button-primary')
    expect(button.attributes('disabled')).toBeDefined()
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    button.element.dispatchEvent(new MouseEvent('click'))
    expect(window.confirm).not.toHaveBeenCalled()
    expect(mockedSymbolApi.replace).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  /** SO 批次冲突时要求按完整快照确认，包括预期不存在项。 */
  it('confirms full native snapshot on batch conflict and resets on auth expiration', async () => {
    mockedSymbolApi.uploadNative
      .mockRejectedValueOnce(new ApiError({
        status: 409,
        code: 'SYMBOL_BATCH_CONFLICT',
        message: 'SO 批次冲突',
        details: [
          { abi: 'arm64-v8a', elfBuildId: 'aabb', incomingSha256: 'b'.repeat(64), current: { ...conflictSymbol, type: 'NATIVE_SO', abi: 'arm64-v8a', elfBuildId: 'aabb', revision: 1 } },
          { abi: 'x86_64', elfBuildId: 'ccdd', incomingSha256: 'c'.repeat(64), current: null },
        ],
      }))
      .mockResolvedValueOnce({ items: [], createdCount: 1, replacedCount: 1, unchangedCount: 0 })

    const wrapper = mount(SymbolUploadDialog, {
      props: {
        open: true,
        appId: 'app-1',
        canEdit: true,
        initialType: 'NATIVE_SO',
        initialAppVersion: '1.1',
        lockAppVersion: true,
        targetAbi: 'arm64-v8a',
        targetElfBuildId: 'aabb',
      },
    })
    await flushPromises()
    expect((wrapper.get('#symbol-app-version').element as HTMLInputElement).readOnly).toBe(true)

    const zip = createFile('zip-bytes', 'symbols.zip', 'application/zip')
    const input = wrapper.get('#symbol-file').element as HTMLInputElement
    Object.defineProperty(input, 'files', { configurable: true, value: [zip] })
    await wrapper.get('#symbol-file').trigger('change')
    await wrapper.get('.symbol-upload-form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('确认整批 SO')
    expect(wrapper.text()).toContain('新建（预期不存在）')
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    await wrapper.get('.symbol-native-conflict .button-primary').trigger('click')
    await flushPromises()

    expect(mockedSymbolApi.uploadNative).toHaveBeenLastCalledWith(
      'app-1',
      '1.1',
      zip,
      { abi: 'arm64-v8a', elfBuildId: 'aabb' },
      [
        { abi: 'arm64-v8a', elfBuildId: 'aabb', symbolId: 'symbol-1', revision: 1 },
        { abi: 'x86_64', elfBuildId: 'ccdd', symbolId: null, revision: null },
      ],
      expect.any(AbortSignal),
    )
    expect(wrapper.emitted('uploaded')?.[0]?.[0]).toMatchObject({ type: 'NATIVE_SO', appVersion: '1.1' })

    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.emitted('close')).toBeTruthy()
  })
})
