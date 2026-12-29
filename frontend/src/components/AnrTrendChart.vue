<script setup lang="ts">
import { observationStyle, singleIndex, useTrendResize } from '../utils/trendDisplay'
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { AnrTrend } from '../types/anr'
import { buildAreaGradient, buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, buildBaseChartOption, readChartTheme } from '../utils/chartTheme'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

/** ANR 趋势图入参：时间桶列表与当前查询粒度。 */
const props = defineProps<{
  points: AnrTrend['points']
  interval: string
}>()

/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例，卸载时统一释放。 */
let chart: echarts.ECharts | null = null

/** 渲染 ANR 事件趋势折线与柔和面积填充。 */
function renderChart(): void {
  if (!chart) {
    return
  }
  /** 本轮绘制复用的主题快照。 */
  const theme = readChartTheme()
  /** 格式化后的时间横轴标签。 */
  const labels = props.points.map((point) => new Date(point.start).toISOString().slice(5, props.interval === 'day' ? 10 : 16).replace('T', ' '))
  /** 各时间桶对应的唯一 ANR 事件数。 */
  const values = props.points.map((point) => point.eventCount)
  /** 单点标注保留顶部空间。 */
  const index = singleIndex(values)
  chart.setOption(buildBaseChartOption({
    animationDuration: 360,
    legend: { right: 18, top: 4 },
    grid: { top: index >= 0 ? 94 : 42, right: 56, bottom: 34, left: 62 },
    tooltip: buildAxisTooltip(theme, {
      formatter: (params: unknown) => {
        /** 当前时间桶对应的提示项。 */
        const item = Array.isArray(params) ? params[0] as { dataIndex: number; axisValue: string } : null
        return item ? `${item.axisValue}<br/>发生次数：${values[item.dataIndex]}<br/>影响设备：${props.points[item.dataIndex]?.deviceCount}` : ''
      },
    }),
    xAxis: buildCategoryXAxis(theme, labels),
    yAxis: buildValueYAxis(theme, { minInterval: 1 }),
    series: [{
      name: 'ANR 事件',
      type: 'line',
      smooth: 0.25,
      ...observationStyle(values, index >= 0 ? `${labels[index]} UTC\nANR ${values[index]} 次 · ${props.points[index].deviceCount} 台设备` : undefined, theme.observation),
      data: values,
      lineStyle: { color: theme.primary, width: 2.5 },
      itemStyle: { color: theme.primary, borderColor: theme.surface, borderWidth: 2 },
      areaStyle: { color: buildAreaGradient(theme, 0.16) },
    }, {
      name: '影响设备', type: 'line', ...observationStyle(props.points.map(point => point.deviceCount)), lineStyle: { type: 'dashed', width: 2 },
      itemStyle: { color: theme.device }, data: props.points.map(point => point.deviceCount),
    }],
  }), true)
  console.debug('[TrendChart] ANR 趋势图已渲染', { points: values.length, interval: props.interval })
}

/** 视口变化时同步调整画布尺寸。 */
function resize(): void {
  chart?.resize()
}

useTrendResize(element, resize)

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    renderChart()
  }
})

watch(() => [props.points, props.interval], renderChart, { deep: true })

onBeforeUnmount(() => {
  chart?.dispose()
  chart = null
})
</script>

<template>
  <p class="subtitle trend-zone">按 UTC 分桶，横轴与提示框均显示 UTC 时间</p>

  <div class="chart-wrap">
    <div ref="element" class="chart" aria-label="ANR 趋势图" />
  </div>
</template>
