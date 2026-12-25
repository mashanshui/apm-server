/** 拒绝采样避免取模偏差，保证同时包含数字、大小写字母。 */
export function randomPassword(): string {
  /** 无空白字符。 */
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
  /** 每轮采样的随机字节。 */
  const bytes = new Uint8Array(32)
  for (;;) {
    window.crypto.getRandomValues(bytes)
    /** 仅在本次生成期间保留。 */
    let result = ''
    for (const byte of bytes) {
      if (byte < 248) result += alphabet[byte % alphabet.length]
      if (result.length === 16) break
    }
    if (result.length === 16 && /[A-Z]/.test(result) && /[a-z]/.test(result) && /\d/.test(result)) return result
  }
}
