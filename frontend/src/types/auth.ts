export interface CurrentUser {
  id: string
  email: string
  displayName: string
  /** 服务端实时判定的平台管理员身份。 */
  platformAdmin: boolean
}

export interface LoginRequest {
  email: string
  password: string
}
