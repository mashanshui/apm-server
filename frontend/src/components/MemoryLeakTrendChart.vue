<script setup lang="ts">
import { observationStyle, singleIndex, useTrendResize } from '../utils/trendDisplay'
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { MemoryLeakTrendMetric, MemoryLeakTrendPoint } from '../types/memoryLeak'
import { buildAreaGradient, buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, buildBaseChartOption, readChartTheme } from '../utils/chartTheme'
/** 趋势与峰值页共用 UTC 桶标签，避免本地时差。 */
function formatDateTime(value: string) {
  return new Date(value).toISOString().slice(5,16).replace('T',' ').replace('-','/')
}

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
  /** 本轮绘制复用的主题快照。 */
  const theme = readChartTheme()
  /** 当前展示的中文指标名。 */
  const metricLabel = props.metric === 'occurrences' ? '发生次数' : '影响设备数'
  /** 按所选指标提取的趋势数值数组。 */
  const values = props.points.map((point) => props.metric === 'occurrences' ? point.occurrenceCount : point.affectedDeviceCount)
  /** UTC 分类时间。 */
  const labels = props.points.map(point => formatDateTime(point.bucketStart))
  /** 单点标注保留顶部空间。 */
  const index = singleIndex(values)
  chart.setOption(buildBaseChartOption({
    animationDuration: 280,
    grid: { top: index >= 0 ? 94 : 20, right: 46, bottom: 44, left: 62 },
    tooltip: buildAxisTooltip(theme, {
      formatter: (params: unknown) => {
        const point = Array.isArray(params) ? (params[0] as { dataIndex?: number }) : {}
        const item = point.dataIndex === undefined ? undefined : props.points[point.dataIndex]
        return item ? `${formatDateTime(item.bucketStart)}<br/>${metricLabel}：<strong>${props.metric === 'occurrences' ? item.occurrenceCount : item.affectedDeviceCount}</strong>` : ''
      },
    }),
    xAxis: buildCategoryXAxis(theme, labels),
    yAxis: buildValueYAxis(theme, { minInterval: 1 }),
    series: [{
      name: metricLabel,
      type: 'line',
      smooth: 0.25,
      ...observationStyle(values, index >= 0 ? `${labels[index]} UTC\n${metricLabel} ${values[index]}${props.metric === 'occurrences' ? ' 次' : ' 台'}` : undefined, theme.observation),
      data: values,
      lineStyle: { color: theme.primary, width: 2.5 },
      itemStyle: { color: theme.primary, borderColor: theme.surface, borderWidth: 1.5 },
      areaStyle: { color: buildAreaGradient(theme, 0.14) },
    }],
  }), true)
  console.debug('[MemoryLeakTrendChart] 内存泄漏趋势图已渲染', { metric: props.metric, points: values.length })
}

/** 视口变化时同步调整图表尺寸。 */
function resize(): void { chart?.resize() }

useTrendResize(element, resize)

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    render()
  }
})
watch(() => [props.points, props.metric], render, { deep: true })
onBeforeUnmount(() => { chart?.dispose(); chart = null })
</script>

<template>
  <p class="subtitle trend-zone">按 UTC 分桶，横轴与提示框均显示 UTC 时间</p>
<div ref="element" class="chart" role="img" aria-label="内存泄漏报告趋势图" />
</template>
