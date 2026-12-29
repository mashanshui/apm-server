<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { buildCategoryXAxis, buildAxisTooltip, buildBaseChartOption, readChartTheme } from '../utils/chartTheme'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])
/** 同一天的两组数据；缺失时断线。 */
const props = defineProps<{
  /** 日期。 */ labels: string[]
  /** 曲线。 */ series: {name: string, data: (number | null)[]}[]
  /** 百分比刻度。 */ percent?: boolean
}>()
/** 画布容器。 */
const element = ref<HTMLDivElement>()
/** 挂载后初始化。 */
let chart: echarts.ECharts | undefined
/** 兼顾侧栏开关。 */
let observer: ResizeObserver | undefined
/** 共享主题与独立刻度。 */
function draw() {
  if (!chart) return
  /** 本轮绘制复用的主题快照。 */
  const theme = readChartTheme()
  chart.setOption(buildBaseChartOption({
    color: [theme.health, theme.device],
    grid: { left: 16, right: 26, bottom: 12, top: 47, containLabel: true },
    legend: { left: 10, top: 4, itemWidth: 17 },
    tooltip: buildAxisTooltip(theme, {}),
    xAxis: { ...buildCategoryXAxis(theme, props.labels), boundaryGap: true },
    yAxis: { type: 'value', minInterval: props.percent ? undefined : 1,
      axisLabel: { formatter: props.percent ? '{value}%' : '{value}' }, splitLine: { lineStyle: {color:theme.healthGrid} } },
    series: props.series.map(s => ({...s, type:'line', connectNulls:false, symbol:'circle', symbolSize:7, showSymbol:true, showAllSymbol:true,
      tooltip: { valueFormatter: (v: unknown) => v == null ? '—' : String(v) + (props.percent ? '%' : '') } })),
  }), true)
}
onMounted(() => {
  if (!element.value) return
  chart = echarts.init(element.value)
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(element.value)
  draw()
})
watch(props, draw)
onBeforeUnmount(() => { observer?.disconnect(); chart?.dispose() })
</script>
<template><div ref="element" style="height:232px" role="img" :aria-label="series.map(s => s.name).join('与') + '每日趋势'" /></template>
