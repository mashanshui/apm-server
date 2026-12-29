import { readdirSync, readFileSync } from 'node:fs'
import { expect, it } from 'vitest'

/** 只允许在已加载的主题分片中声明全局变量。 */
const entry = readFileSync('src/style.css', 'utf8')
/** 排除注释中的示例声明。 */
const globals = new Set<string>()
for (const file of readdirSync('src/styles/tokens').filter(name => name.endsWith('.css'))) {
  if (!entry.includes('./styles/tokens/' + file)) continue
  /** 当前分片中的声明。 */
  const css = readFileSync('src/styles/tokens/' + file, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')
  for (const [, name] of css.matchAll(/(--[\w-]+)\s*:/g)) globals.add(name)
}

/** 只检查展示相关的上下文，避免误报路由锚点、业务 ID、图形坐标和列宽。 */
function inspect(file: string, source: string): string[] {
  /** 抹掉注释但保留换行，便于直接定位源文件。 */
  const code = source.replace(/\/\*[\s\S]*?\*\/|<!--[\s\S]*?-->|^\s*\/\/.*$/gm, comment => comment.replace(/[^\n]/g, ' '))
  /** 一次列出所有违规位置，便于逐处修复。 */
  const errors: string[] = []
  /** 起始位置指向违规声明所在行。 */
  function report(index: number, rule: string) {
    errors.push(file + ':' + code.slice(0, index).split('\n').length + ' ' + rule)
  }

  /** 局部几何变量可由同文件的 CSS 或 Vue 动态样式提供。跨组件可选值须有备用值。 */
  const local = new Set(Array.from(code.matchAll(/(--[\w-]+)['"]?\s*:/g), match => match[1]))
  for (const match of code.matchAll(/var\(\s*(--[\w-]+)\s*\)/g)) {
    if (!globals.has(match[1]) && !local.has(match[1])) report(match.index, '变量未定义或未加载 ' + match[1])
  }

  /** 覆盖 CSS、内联样式、SVG 属性和图表选项中的直接配色。 */
  const literal = /#[\da-f]{3,4}\b|#[\da-f]{6}(?:[\da-f]{2})?\b|(?:rgba?|hsla?|oklch)\s*\(|color\(\s*(?:srgb|display-p3)\s|\b(?:white|black|red|green|blue)\b/i
  /** 仅匹配着色属性的值，排除 CSS 选择器。 */
  const declarations = /\b(?:[\w-]*color|background(?:-image)?|border(?:-[\w-]+)?|box-shadow|text-shadow|fill|stroke|shadowColor)\s*[:=]\s*([^;{}<>\n]+)/gi
  for (const match of code.matchAll(declarations)) {
    if (literal.test(match[1].replace(/var\(--[\w-]+\)/g, ''))) report(match.index, '颜色应来自主题变量')
  }
  /** 图表调色板、渐变参数及绘制函数的返回值也可能直接写入颜色。 */
  if (/chart|trend|flame|timeline/i.test(file)) {
    for (const match of code.matchAll(/['"`]\s*(?:#[\da-f]{3,8}\b|(?:rgba?|hsla?|oklch)\s*\()/gi)) {
      report(match.index, '绘图色值应来自主题')
    }
  }
  for (const match of code.matchAll(/:root\s*\{[^}]*?--[\w-]+\s*:/g)) report(match.index, '全局变量应在主题目录定义')
  for (const match of code.matchAll(/\bborder-radius\s*:[^;{}\n]*?\b\d+(?:\.\d+)?px/g)) report(match.index, '圆角应使用变量')
  for (const match of code.matchAll(/([^{};<>]+)\{([^{}]*)\}/g)) {
    if (!/\b(?:button|input|select|textarea)\b|\.app-select-trigger\b/.test(match[1])) continue
    /** 仅约束标准高度档位，独立的时间轴和图标几何尺寸不参与。 */
    const height = /\b(?:min-)?height\s*:\s*(?:32|34|36|38)px\b/.exec(match[2])
    if (height) report(match.index + match[1].length + 1 + height.index, '标准控件高度应使用变量')
  }
  if (file !== 'components/AppSelect.vue') {
    for (const match of code.matchAll(/<select(?=[\s/>])/gi)) report(match.index, '下拉框应使用 AppSelect')
  }
  return errors
}

/** 测试发现机制使用源码目录，新增业务文件无需手动登记。 */
it('生产页面、控件和图表统一使用主题', () => {
  /** 主题定义由独立的变量依赖测试覆盖。 */
  const files = readdirSync('src', { recursive: true, encoding: 'utf8' }).map(file => file.replaceAll('\\', '/')).filter(file =>
    /\.(?:vue|css|ts)$/.test(file) && !file.endsWith('.test.ts') && !file.startsWith('styles/tokens/'))
  expect(files).toContain('style.css')
  expect(files).toContain('utils/chartTheme.ts')
  expect(files.flatMap(file => inspect(file, readFileSync('src/' + file, 'utf8')))).toEqual([])
})

/** 变更检查器时，同时验证会拦截的反例与可保留的专用布局。 */
it('规则能定位硬编码，允许选择器、注释、锚点与专用几何', () => {
  expect(inspect('List.vue', '<!-- <select> -->\n<select name="app">')).toEqual(['List.vue:2 下拉框应使用 AppSelect'])
  expect(inspect('components/AppSelect.vue', '<select hidden>')).toEqual([])
  expect(inspect('List.vue', '<a href="#abc">跳转</a> /* color: #fff */ #abc { width: 34px } .axis { height: 38px }')).toEqual([])
  expect(inspect('Flame.vue', '<rect :fill="color(rect)"/>')).toEqual([])
  expect(inspect('Panel.vue', '.card { color:var(--unknown) }')).toEqual(['Panel.vue:1 变量未定义或未加载 --unknown'])
  expect(inspect('Panel.vue', '.card { --offset: 2px; top:var(--offset); color:var(--text) }')).toEqual([])
  expect(inspect('List.vue', '<path fill="#aabbcc"/>')).toHaveLength(1)
  expect(inspect('List.vue', '<span style="color: rgb(1, 2, 3)">')).toHaveLength(1)
  expect(inspect('chart.ts', "return ['#123456']")).toHaveLength(1)
  expect(inspect('form.css', ':root { --primary: red } .button {\n height: 36px; border-radius: 6px }')).toEqual([
    'form.css:1 全局变量应在主题目录定义', 'form.css:2 圆角应使用变量', 'form.css:2 标准控件高度应使用变量',
  ])
})
