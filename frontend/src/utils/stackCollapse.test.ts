import { expect, it } from 'vitest'
import { chainLines, collapse, frameLines, nativeLines, textLines } from './stackCollapse'

/** 混合 Java、锁与系统库的多线程样本。 */
const run = 'at os.A.a()\nat os.B.b()\nat os.C.c()'
it('折叠仅影响同一线程的连续帧并保留原索引', () => {
  // 两个独立段。
  const lines = textLines(`"main" prio=5\n${run}\n- locked\n"worker" tid=2\n${run}`)
  expect(collapse(lines).filter(r => 'count' in r)).toEqual([{ index: 1, count: 1 }, { index: 6, count: 1 }])
  expect(collapse(lines, new Set([6])).filter(r => 'line' in r).map(r => r.index)).toEqual([0,1,3,4,5,6,7,8])
  expect(collapse(textLines(run + '\n' + run))[1]).toEqual({ index: 0, count: 4 })
})
it('异常边界、业务帧和未知路径不合并', () => {
  expect(textLines('Caused by: A\nat my.app.C.f()\nCaused by: B\nnative: #01 pc abc /system/lib.so\n#02 pc ab /data/a', 'my.app')
    .map(l => l.kind)).toEqual(['header','app','header','system','meta'])
})

it('业务标记优先于包名，短段和异常边界不参与折叠', () => {
  // 显式非业务帧不能根据包名重新标记。
  const frame = { className: 'my.app.A', methodName: 'run', applicationFrame: false }
  // 首个节点恰好有两个系统帧。
  const lines = chainLines({ kind: 'jvm', fatal: true, throwableChain: [
    { type: 'A', message: null, frames: [frame, frame] },
    { type: 'B', message: '原因', frames: [frame, { ...frame, applicationFrame: null }] },
  ] }, 'my.app')
  expect(lines[3].text).toBe('Caused by: B: 原因')
  expect(lines.map(l => l.kind)).toEqual(['header', 'system', 'system', 'header', 'system', 'app'])
  expect(collapse(lines)).toHaveLength(lines.length)
  expect(frameLines([{ ...frame, applicationFrame: null }])[0].kind).toBe('system')
})

it('Native 仅折叠系统目录，未知模块不冒充应用帧', () => {
  // 系统和应用模块使用不同的物理身份。
  const modules = ['/system/', '/apex/', '/vendor/', '/data/app/'].map((path, index) => ({
    id: String(index), abi: 'arm64-v8a', name: 'lib.so', path: path + 'lib.so',
  }))
  // 最后一帧缺少模块路径。
  const frames = [0, 1, 2, 3, 4].map(index => ({
    index, moduleId: String(index), relativePc: '0x0', resolution: { status: 'pending' as const, reason: 'missing_so' },
  }))
  expect(nativeLines(frames, modules).map(l => l.kind)).toEqual(['system', 'system', 'system', 'app', 'meta'])
})
