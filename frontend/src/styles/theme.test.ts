import { readdirSync, readFileSync } from 'node:fs'
import { expect, it } from 'vitest'

/** 读取实际生产变量，避免测试另存一套配色。 */
const tokens = readdirSync('src/styles/tokens').filter(file => file.endsWith('.css'))

/** 同一名称只能由一处定义，别名必须最终指向具体值。 */
it('主题变量无重名、循环和悬空别名', () => {
  /** 收集所有文件中的变量后再递归核对，允许跨文件引用。 */
  const values = new Map<string, string>()
  for (const file of tokens) {
    /** 当前主题分片源码。 */
    const css = readFileSync(`src/styles/tokens/${file}`, 'utf8')
    for (const [, name, value] of css.matchAll(/(--[\w-]+):\s*([^;]+);/g)) {
      expect(values.has(name), name).toBe(false)
      values.set(name, value)
    }
  }
  /** 仅检查当前路径，多个变量可以共享依赖。 */
  function check(name: string, path: string[]) {
    expect(path, name).not.toContain(name)
    expect(values.has(name), name).toBe(true)
    for (const [, dependency] of values.get(name)!.matchAll(/var\((--[\w-]+)/g)) {
      check(dependency, [...path, name])
    }
  }
  for (const name of values.keys()) check(name, [])
  expect(values.get('--primary')).toBe('rgb(var(--primary-rgb))')
  expect(values.get('--flame-match')).toBe('#c86614')
  expect(['xs', 'sm', 'md', 'lg'].map(size => values.get('--control-' + size))).toEqual(['32px', '34px', '36px', '38px'])
})

/** 调小表单高度时，显式尺寸不能被工具栏按钮的默认最小高度覆盖。 */
it('按钮的高度和最小高度遵循同一档位', () => {
  /** 未显式设置最小高度的按钮继承基础规则。 */
  const css = readFileSync('src/styles/controls.css', 'utf8')
  /** 按类提取同一规则块的高度约束。 */
  function rule(name: string) {
    return css.split('.button' + name + ' {')[1].split('}')[0]
  }
  for (const size of ['xs', 'sm', 'md', 'lg']) {
    /** 实际生效的高度下限。 */
    const minimum = rule('-' + size).match(/min-height:\s*([^;]+)/)?.[1] ?? rule('').match(/min-height:\s*([^;]+)/)?.[1]
    expect(minimum).toBe('var(--control-' + size + ')')
  }
})

/** 同色不代表同用途，防止按色值归并时引入跨模块依赖。 */
it('局部诊断、弹窗和辅助文字使用独立语义', () => {
  /** 消费端与必须使用的变量。 */
  const usages = {
    'components/CrashReports.vue': '--crash-report-bg',
    'components/HelpPopover.vue': '--help-divider',
    'components/SymbolUploadDialog.vue': '--upload-picker-bg',
    'components/JankFlameGraph.vue': '--flame-unknown',
    'components/NativeFrameList.vue': '--native-status-bg',
    'views/UserAnalysisView.vue': '--leading-20px',
    'styles/feedback.css': '--status-icon',
    'styles/copy.css': '--copy-disabled',
    'styles/login.css': '--auth-feature-text',
    'styles/diagnostics.css': '--metric-primary-text',
  }
  for (const [file, name] of Object.entries(usages)) {
    expect(readFileSync('src/' + file, 'utf8').includes('var(' + name + ')'), file).toBe(true)
  }
})
