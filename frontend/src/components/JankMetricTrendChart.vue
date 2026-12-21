<script setup lang="ts">
import { observationStyle, singleIndex, useTrendResize } from '../utils/trendDisplay'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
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

/** 各算法独立判定缺样。 */
const dataset = computed(() => buildMetricChartData(props.metric, props.points))
/** 同一桶的孤立序列共用文字摘要，避免画布内重叠。 */
const observations = computed(() => {
  /** 依照已有桶顺序分组。 */
  const { series, buckets } = dataset.value
  /** 各序列的孤立点下标。 */
  const indices = series.map(item => singleIndex(item.data))
  return buckets.flatMap((bucket, index) => {
    if (!indices.includes(index)) return []
    /** 保留版本及有效样本数。 */
    const samples = props.points.filter(point => point.bucketStart === bucket && point.validRecords > 0)
    /** 同桶各指标。 */
    const values = series.filter(item => item.data[index] != null).map(item => item.name + ' ' + item.data[index])
    return [(props.metric === 'fps' ? formatDate(bucket) + ' 本地' : suspensionDate(bucket)) + ' · '
      + samples.map(point => point.algorithmVersion + ' ' + point.validRecords + (props.metric === 'fps' ? ' 条有效记录' : ' 个有效设备日')).join('、')
      + ' · ' + values.join('，')]
  })
})
/** 全空时不绘制占位零点。 */
const available = computed(() => dataset.value.series.some(item => item.data.some(Number.isFinite)))

/** 渲染多算法版本平均值与分位数趋势，缺失时间桶保持断线。 */
function render(): void {
  if (!chart) return
  /** 整理后的时间桶与多序列数据。 */
  const data = dataset.value
  /** 统一调色板后的折线序列。 */
  const series = data.series.map((item, index) => ({
    name: item.name,
    type: 'line' as const,
    ...observationStyle(item.data),
    showSymbol: true,
    lineStyle: { width: 2 },
    itemStyle: { color: CHART_PALETTE[index % CHART_PALETTE.length] },
    data: item.data,
  }))
  chart.setOption({
    animationDuration: 340,
    color: [...CHART_PALETTE],
    // UTC 日期比 FPS 时间标签长，末日居中显示时保留半个标签的宽度。
    grid: { top: 58, right: props.metric === 'fps' ? 60 : 68, bottom: 36, left: 56 },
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

useTrendResize(element, resize)

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    render()
  }
})
watch(() => [props.metric, props.points], render, { deep: true })
onBeforeUnmount(() => { chart?.dispose(); chart = null })
</script>

<template>
  <p class="subtitle trend-zone">按 UTC 分桶，横轴与提示框显示 {{ metric === 'fps' ? '本地时间' : 'UTC' }}</p>

  <p v-if="!available" class="empty-state">当前范围没有有效观测</p>
  <p v-for="line in observations" :key="line" class="trend-reading">{{ line }}（{{ metric === 'fps' ? '帧/秒' : '秒/小时前台时长' }}）</p>
  <div v-show="available" ref="element" class="chart metric-chart" role="img" :aria-label="`${metric === 'fps' ? 'FPS' : '设备日挂起率'}多算法版本平均值和分位数趋势图`" />
</template>
