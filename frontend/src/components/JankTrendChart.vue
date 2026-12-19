<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { JankTrendPoint } from '../types/jank'
import { buildAxisTooltip, buildCategoryXAxis, buildValueYAxis } from '../utils/chartTheme'
import { formatDateTime } from '../utils/format'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

/** 卡顿趋势图入参：卡顿时间桶与粒度。 */
const props = defineProps<{ points: JankTrendPoint[]; interval: string }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 当前指标。 */
const mode = ref('次数')
/** 下钻时间桶。 */
const emit = defineEmits<{ drill: [point: JankTrendPoint] }>()
/** 切换趋势保留缺失值。 */
function render(): void {
  if (!chart) return
  /** 格式化后的时间桶标签。 */
  const labels = props.points.map((point) => formatDateTime(point.bucketStart))
  /** 卡顿事件序列。 */
  const events = props.points.map((point) => point.stats.jankEvents)
  /** 受影响设备序列。 */
  const devices = props.points.map((point) => point.stats.affectedDevices)
  chart.setOption(
    {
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
      series:
        mode.value === '耗时'
          ? (['p50Ms', 'p90Ms', 'p99Ms'] as const).map((key) => ({
              type: 'line',
              name: key.slice(0, 3).toUpperCase() + ' (ms)',
              data: props.points.map((p) => p.stats.exactMessageDuration[key]),
            }))
          : [
              {
                type: 'line',
                name: mode.value,
                data: mode.value === '次数' ? events : devices,
                areaStyle: { opacity: 0.08 },
              },
            ],
    },
    true,
  )
  console.debug('[JankTrendChart] 卡顿趋势图已渲染', { points: labels.length, interval: props.interval })
}

/** 视口变化时同步调整图表尺寸。 */
function resize(): void {
  chart?.resize()
}

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    chart.on('click', (event) => {
      if (props.points[event.dataIndex]) emit('drill', props.points[event.dataIndex])
    })
    render()
    window.addEventListener('resize', resize)
  }
})
watch(() => [props.points, props.interval, mode.value], render, { deep: true })
onBeforeUnmount(() => {
  window.removeEventListener('resize', resize)
  chart?.dispose()
  chart = null
})
</script>

<template>
  <button
    v-for="m in ['次数', '影响设备', '耗时']"
    :key="m"
    class="button"
    :class="{ 'button-primary': mode === m }"
    @click="mode = m"
  >
    {{ m }}
  </button>
  <div class="chart-wrap">
    <div ref="element" class="chart" role="img" aria-label="卡顿事件与受影响设备趋势图" />
  </div>
</template>
