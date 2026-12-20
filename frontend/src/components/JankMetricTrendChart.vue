<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { JankMetric, MetricTrendPoint } from '../types/jank'
import { buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, CHART_PALETTE } from '../utils/chartTheme'
import { formatDate } from '../utils/format'
import { buildMetricChartData, suspensionDate } from '../utils/jankMetricChart'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

/** 卡顿指标趋势图入参：指标类型与多算法版本时间点。 */
const props = defineProps<{ metric: JankMetric; points: MetricTrendPoint[] }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 渲染多算法版本平均值与分位数趋势，缺失时间桶保持断线。 */
function render(): void {
  if (!chart) return
  /** 整理后的时间桶与多序列数据。 */
  const data = buildMetricChartData(props.metric, props.points)
  /** 统一调色板后的折线序列。 */
  const series = data.series.map((item, index) => ({
    name: item.name,
    type: 'line' as const,
    connectNulls: false,
    showSymbol: true,
    symbol: 'circle',
    symbolSize: 5,
    lineStyle: { width: 2 },
    itemStyle: { color: CHART_PALETTE[index % CHART_PALETTE.length] },
    data: item.data,
  }))
  chart.setOption({
    animationDuration: 340,
    color: [...CHART_PALETTE],
    // UTC 日期比 FPS 时间标签长，末日居中显示时保留半个标签的宽度。
    grid: { top: 58, right: props.metric === 'fps' ? 24 : 68, bottom: 36, left: 56 },
    tooltip: buildAxisTooltip(),
    legend: {
      type: 'scroll',
      top: 8,
      left: 12,
      right: 12,
      itemWidth: 12,
      itemHeight: 8,
      textStyle: { color: '#475569', fontSize: 11 },
    },
    xAxis: buildCategoryXAxis(data.buckets.map(props.metric === 'fps' ? formatDate : suspensionDate)),
    yAxis: buildValueYAxis({
      name: props.metric === 'fps' ? '帧/秒' : '秒/小时前台时长',
    }),
    series,
  }, true)
  console.debug('[JankMetricTrendChart] 卡顿指标趋势图已渲染', { metric: props.metric, seriesCount: series.length })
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
watch(() => [props.metric, props.points], render, { deep: true })
onBeforeUnmount(() => { window.removeEventListener('resize', resize); chart?.dispose(); chart = null })
</script>

<template><div ref="element" class="chart metric-chart" role="img" :aria-label="`${metric === 'fps' ? 'FPS' : '设备日挂起率'}多算法版本平均值和分位数趋势图`" /></template>
