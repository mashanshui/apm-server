/** 只去除首尾 ASCII 空白，保留 Unicode 空格、内部符号及前导零。 */
export function cleanDimension(value: string) {
  return value.replace(/^[\x09-\x0d ]+|[\x09-\x0d ]+$/g, '')
}
