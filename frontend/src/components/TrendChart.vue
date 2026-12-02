<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { CrashTrendPoint } from '../types/crash'
import { buildAreaGradient, buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, CHART_COLORS } from '../utils/chartTheme'
import { formatDate } from '../utils/format'

echarts.use([LineChart, GridComponent, TooltipComponent, CanvasRenderer])

/** Crash 趋势图入参：时间桶列表与当前查询粒度。 */
const props = defineProps<{
  points: CrashTrendPoint[]
  interval: string
}>()

/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例，卸载时统一释放。 */
let chart: echarts.ECharts | null = null

/** 渲染 Crash 事件趋势折线与柔和面积填充。 */
function renderChart(): void {
  if (!chart) {
    return
  }
  /** 格式化后的时间横轴标签。 */
  const labels = props.points.map((point) => formatDate(point.bucketStart))
  /** 各时间桶对应的唯一 Crash 事件数。 */
  const values = props.points.map((point) => point.stats.crashEvents)
  chart.setOption({
    animationDuration: 360,
    grid: { top: 20, right: 24, bottom: 34, left: 48 },
    tooltip: buildAxisTooltip({
      formatter: (params: unknown) => {
        const item = Array.isArray(params) ? params[0] as { dataIndex: number; axisValue: string } : null
        return item ? `${item.axisValue}<br/>Crash 事件：<strong>${values[item.dataIndex] ?? 0}</strong>` : ''
      },
    }),
    xAxis: buildCategoryXAxis(labels),
    yAxis: buildValueYAxis({ minInterval: 1 }),
    series: [{
      name: 'Crash 事件',
      type: 'line',
      smooth: 0.25,
      symbol: 'circle',
      symbolSize: 6,
      showSymbol: values.length <= 24,
      data: values,
      lineStyle: { color: CHART_COLORS.primary, width: 2.5 },
      itemStyle: { color: CHART_COLORS.primary, borderColor: '#ffffff', borderWidth: 2 },
      areaStyle: { color: buildAreaGradient('rgba(14, 98, 208, 0.16)', 'rgba(14, 98, 208, 0.01)') },
    }],
  }, true)
  console.debug('[TrendChart] Crash 趋势图已渲染', { points: values.length, interval: props.interval })
}

/** 视口变化时同步调整画布尺寸。 */
function resize(): void {
  chart?.resize()
}

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    renderChart()
    window.addEventListener('resize', resize)
  }
})

watch(() => [props.points, props.interval], renderChart, { deep: true })

onBeforeUnmount(() => {
  window.removeEventListener('resize', resize)
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div class="chart-wrap">
    <div ref="element" class="chart" aria-label="Crash 趋势图" />
  </div>
</template>
