import { requestJson } from './http'
import type { AppSdkConfigView, SdkRemoteConfigPayload } from '../types/sdkConfig'

/** 应用级 SDK 远程配置控制台 API 客户端。 */
export const sdkConfigApi = {
  /** 读取应用当前 SDK 远程配置视图。 */
  async get(appId: string, signal?: AbortSignal): Promise<AppSdkConfigView> {
    const result = await requestJson<AppSdkConfigView>(
      `/api/v1/apps/${encodeURIComponent(appId)}/sdk-config`,
      { method: 'GET', signal },
    )
    console.info('[sdkConfigApi] 读取应用 SDK 配置成功', {
      appId,
      version: result.version,
      customized: result.customized,
    })
    return result
  },

  /** 保存并发布应用级 SDK 远程配置。 */
  async update(appId: string, payload: SdkRemoteConfigPayload): Promise<AppSdkConfigView> {
    const result = await requestJson<AppSdkConfigView>(
      `/api/v1/apps/${encodeURIComponent(appId)}/sdk-config`,
      {
        method: 'PUT',
        body: JSON.stringify(payload),
      },
    )
    console.info('[sdkConfigApi] 发布应用 SDK 配置成功', {
      appId,
      version: result.version,
    })
    return result
  },

  /** 恢复应用 SDK 配置为默认态。 */
  async reset(appId: string): Promise<AppSdkConfigView> {
    const result = await requestJson<AppSdkConfigView>(
      `/api/v1/apps/${encodeURIComponent(appId)}/sdk-config`,
      { method: 'DELETE' },
    )
    console.info('[sdkConfigApi] 恢复应用 SDK 默认配置成功', {
      appId,
      version: result.version,
    })
    return result
  },
}
