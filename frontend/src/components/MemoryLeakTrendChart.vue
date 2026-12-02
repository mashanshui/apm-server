<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { MemoryLeakTrendMetric, MemoryLeakTrendPoint } from '../types/memoryLeak'
import { buildAreaGradient, buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, CHART_COLORS } from '../utils/chartTheme'
import { formatDateTime } from '../utils/format'

echarts.use([LineChart, GridComponent, TooltipComponent, CanvasRenderer])

/** 内存泄漏趋势图入参：时间桶列表与当前指标维度。 */
const props = defineProps<{ points: MemoryLeakTrendPoint[]; metric: MemoryLeakTrendMetric }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 渲染内存泄漏疑似问题发生次数或影响设备数趋势。 */
function render(): void {
  if (!chart) return
  /** 当前展示的中文指标名。 */
  const metricLabel = props.metric === 'occurrences' ? '发生次数' : '影响设备数'
  /** 按所选指标提取的趋势数值数组。 */
  const seriesValues = props.points.map((point) => props.metric === 'occurrences' ? point.occurrenceCount : point.affectedDeviceCount)
  chart.setOption({
    animationDuration: 280,
    grid: { top: 20, right: 24, bottom: 44, left: 48 },
    tooltip: buildAxisTooltip({
      formatter: (params: unknown) => {
        const point = Array.isArray(params) ? (params[0] as { dataIndex?: number }) : {}
        const item = point.dataIndex === undefined ? undefined : props.points[point.dataIndex]
        return item ? `${formatDateTime(item.bucketStart)}<br/>${metricLabel}：<strong>${props.metric === 'occurrences' ? item.occurrenceCount : item.affectedDeviceCount}</strong>` : ''
      },
    }),
    xAxis: buildCategoryXAxis(props.points.map((point) => formatDateTime(point.bucketStart))),
    yAxis: buildValueYAxis({ minInterval: 1 }),
    series: [{
      name: metricLabel,
      type: 'line',
      smooth: 0.25,
      symbol: 'circle',
      symbolSize: 5,
      showSymbol: seriesValues.length <= 24,
      data: seriesValues,
      lineStyle: { color: CHART_COLORS.primary, width: 2.5 },
      itemStyle: { color: CHART_COLORS.primary, borderColor: '#ffffff', borderWidth: 1.5 },
      areaStyle: { color: buildAreaGradient('rgba(14, 98, 208, 0.14)', 'rgba(14, 98, 208, 0.01)') },
    }],
  }, true)
  console.debug('[MemoryLeakTrendChart] 内存泄漏趋势图已渲染', { metric: props.metric, points: seriesValues.length })
}

/** 视口变化时同步调整图表尺寸。 */
function resize(): void { chart?.resize() }

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    render()
    window.addEventListener('resize', resize)
  }
})
watch(() => [props.points, props.metric], render, { deep: true })
onBeforeUnmount(() => { window.removeEventListener('resize', resize); chart?.dispose(); chart = null })
</script>

<template><div ref="element" class="chart" role="img" aria-label="内存泄漏报告趋势图" /></template>
