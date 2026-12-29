import { onBeforeUnmount, onMounted, type Ref } from 'vue'

/** 仅统计有效观测，真实零同样有效。 */
export function singleIndex(values: readonly (number | null)[]) {
  /** 首个有效点。 */
  const index = values.findIndex(Number.isFinite)
  return index >= 0 && !values.slice(index + 1).some(Number.isFinite) ? index : -1
}

/** 孤立点向图内标注，多系列改用画布外的合并摘要。 */
export function observationStyle(values: (number | null)[], caption?: string, labelStyle?: { color: string; backgroundColor: string; borderRadius: number }) {
  /** 相对位置用于首尾对齐。 */
  const index = singleIndex(values)
  /** 单桶位于类目轴中心。 */
  const position = values.length > 1 ? index / (values.length - 1) : 0.5
  return {
    cursor: 'default', connectNulls: false, symbol: 'circle',
    symbolSize: index >= 0 ? 12 : 6, showSymbol: index >= 0 || values.length <= 24 || values.includes(null),
    showAllSymbol: true,
    label: index >= 0 && caption ? {
      show: true, position: 'top', align: position > 0.65 ? 'right' : position < 0.35 ? 'left' : 'center',
      distance: 9, lineHeight: 18, ...labelStyle,
      padding: [5, 9], formatter: caption,
    } : { show: false },
  }
}

/** 监听容器真实尺寸，覆盖侧栏切换以及折叠恢复。 */
export function useTrendResize(element: Ref<HTMLDivElement | null>, resize: () => void) {
  /** 当前图表独立释放监听。 */
  let observer: ResizeObserver | undefined
  onMounted(() => {
    if (element.value && typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(() => {
        if (element.value?.clientWidth && element.value.clientHeight) resize()
      })
      observer.observe(element.value)
    } else window.addEventListener('resize', resize)
  })
  onBeforeUnmount(() => {
    observer?.disconnect()
    window.removeEventListener('resize', resize)
  })
}
