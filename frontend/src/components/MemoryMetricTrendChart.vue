<script setup lang="ts">
import { observationStyle, singleIndex, useTrendResize } from '../utils/trendDisplay'
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { MemoryMetric, MemoryPercentile, MemoryTrendPoint } from '../types/memory'
import { buildAreaGradient, buildAxisTooltip, buildBaseChartOption, buildCategoryXAxis, buildValueYAxis, readChartTheme } from '../utils/chartTheme'

echarts.use([LineChart, GridComponent, TooltipComponent, CanvasRenderer])

/** 内存指标趋势图入参：指标类型、分位数与 UTC 分桶点位。 */
const emit = defineEmits<{ bucket: [point: MemoryTrendPoint] }>()
/** 由父视图持有时间窗。 */
const props = defineProps<{ metric: MemoryMetric; percentile: MemoryPercentile; points: MemoryTrendPoint[]; selectable?: boolean }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 内存指标展示名称映射。 */
const names: Record<MemoryMetric, string> = { pss: 'PSS', vss: 'VSS', java_heap: 'Java 堆' }
/** 分位数对应的字节字段映射。 */
const fields: Record<MemoryPercentile, `${MemoryPercentile}Bytes`> = {
  p50: 'p50Bytes', p90: 'p90Bytes', p95: 'p95Bytes', p99: 'p99Bytes',
}

/** 服务端按 UTC 分桶，横轴也固定使用 UTC，避免浏览器时区改变桶标签。 */
function formatUtcDate(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'UTC', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
  }).format(date)
}

/** 渲染内存运行峰值分位趋势：先换算为 MiB 再由 ECharts 生成规整整数刻度，空桶保持断线不插值。 */
function render(): void {
  if (!chart) return
  /** 本轮绘制复用的主题快照。 */
  const theme = readChartTheme()
  /** 当前展示分位数对应的字段名。 */
  const field = fields[props.percentile]
  /** 先将字节转换为 MiB 数值，避免 Y 轴按 10 进制字节数自动拆分出 95.4 / 190.7 等非整数刻度。 */
  const values = props.points.map(point => {
    if (!point.runCount) return null
    const raw = point[field]
    return raw == null ? null : Number((raw / 1_048_576).toFixed(2))
  })
  /** 唯一有效桶。 */
  const singleIdx = singleIndex(values)
  const single = props.points[singleIdx]
  const singleMib = singleIdx >= 0 ? values[singleIdx] : null
  chart.setOption(buildBaseChartOption({
    animationDuration: 300,
    grid: { top: single ? 80 : 36, right: 62, bottom: 36, left: 64 },
    tooltip: buildAxisTooltip(theme, {
      valueFormatter: (value: unknown) => value === null || value === undefined ? '—' : `${Number(value).toFixed(2)} MiB`,
    }),
    xAxis: { ...buildCategoryXAxis(theme, props.points.map((point) => formatUtcDate(point.bucketStart))), boundaryGap: true },
    yAxis: buildValueYAxis(theme, {
      name: 'MiB',
      axisLabel: {
        color: theme.axisLabel,
        fontSize: theme.axisSize,
        formatter: (value: number) => Number.isInteger(value) ? String(value) : value.toFixed(1),
      },
    }),
    series: [{
      name: `${names[props.metric]} ${props.percentile.toUpperCase()}`,
      type: 'line',
      ...observationStyle(values, single && singleMib != null ? `${formatUtcDate(single.bucketStart)} UTC\n${singleMib.toFixed(2)} MiB · ${single.runCount} 次运行` : undefined, theme.observation),
      showSymbol: true,
      cursor: props.selectable ? 'pointer' : 'default',
      lineStyle: { color: theme.primary, width: 2.5 },
      itemStyle: { color: theme.primary, borderColor: theme.surface, borderWidth: 1.5 },
      areaStyle: { color: buildAreaGradient(theme, 0.14) },
      data: values,
    }],
  }), true)
  console.debug('[MemoryMetricTrendChart] 内存指标趋势图已渲染', { metric: props.metric, percentile: props.percentile, points: props.points.length })
}

/** 视口变化时同步调整图表尺寸。 */
function resize(): void { chart?.resize() }

useTrendResize(element, resize)

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    // 整个时间桶可点击，无需精确命中折线上的标记。
    if (props.selectable) chart.getZr().on('click', event => {
      /** 限定绘图区，排除坐标标签和图外点击。 */
      const pixel = [event.offsetX, event.offsetY]
      if (!chart?.containPixel('grid', pixel)) return
      /** 类目轴将点击位置映射为桶索引。 */
      const index = chart.convertFromPixel({ xAxisIndex: 0 }, event.offsetX)
      /** 与键盘选择使用相同的有效性检查。 */
      const point = props.points[Number(index)]
      if (point?.runCount && point[fields[props.percentile]] != null) emit('bucket', point)
    })
    render()
  }
})
watch(() => [props.metric, props.percentile, props.points], render, { deep: true })
onBeforeUnmount(() => { chart?.dispose(); chart = null })
</script>

<template>
  <div ref="element" class="chart metric-chart" role="img" :aria-label="`${metric} ${percentile} 内存趋势图，单位 MiB`" />
</template>

<style scoped>
.metric-chart { width:auto; }
</style>
