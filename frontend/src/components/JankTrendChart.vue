<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { JankTrendPoint } from '../types/jank'
import { buildAreaGradient, buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, CHART_COLORS } from '../utils/chartTheme'
import { formatDate } from '../utils/format'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

/** 卡顿趋势图入参：卡顿时间桶与粒度。 */
const props = defineProps<{ points: JankTrendPoint[]; interval: string }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 渲染卡顿事件与受影响设备双折线趋势。 */
function render(): void {
  if (!chart) return
  /** 格式化后的时间桶标签。 */
  const labels = props.points.map((point) => formatDate(point.bucketStart))
  /** 卡顿事件序列。 */
  const events = props.points.map((point) => point.stats.jankEvents)
  /** 受影响设备序列。 */
  const devices = props.points.map((point) => point.stats.affectedDevices)
  chart.setOption({
    animationDuration: 340,
    grid: { top: 42, right: 24, bottom: 34, left: 48 },
    legend: {
      top: 4,
      right: 16,
      itemWidth: 12,
      itemHeight: 8,
      textStyle: { color: '#475569', fontSize: 11.5 },
    },
    tooltip: buildAxisTooltip(),
    xAxis: buildCategoryXAxis(labels),
    yAxis: buildValueYAxis({ minInterval: 1 }),
    series: [
      {
        name: '卡顿事件',
        type: 'line',
        smooth: 0.25,
        symbol: 'circle',
        symbolSize: 6,
        showSymbol: events.length <= 24,
        data: events,
        lineStyle: { color: CHART_COLORS.primary, width: 2.5 },
        itemStyle: { color: CHART_COLORS.primary, borderColor: '#ffffff', borderWidth: 2 },
        areaStyle: { color: buildAreaGradient('rgba(14, 98, 208, 0.13)', 'rgba(14, 98, 208, 0.01)') },
      },
      {
        name: '受影响设备',
        type: 'line',
        smooth: 0.25,
        symbol: 'circle',
        symbolSize: 5,
        showSymbol: devices.length <= 24,
        data: devices,
        lineStyle: { color: CHART_COLORS.secondary, width: 2 },
        itemStyle: { color: CHART_COLORS.secondary, borderColor: '#ffffff', borderWidth: 1.5 },
      },
    ],
  }, true)
  console.debug('[JankTrendChart] 卡顿趋势图已渲染', { points: labels.length, interval: props.interval })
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
watch(() => [props.points, props.interval], render, { deep: true })
onBeforeUnmount(() => { window.removeEventListener('resize', resize); chart?.dispose(); chart = null })
</script>

<template>
  <div class="chart-wrap">
    <div ref="element" class="chart" role="img" aria-label="卡顿事件与受影响设备趋势图" />
  </div>
</template>
