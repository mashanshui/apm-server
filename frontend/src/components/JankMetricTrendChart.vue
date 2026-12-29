<script setup lang="ts">
import { observationStyle, singleIndex, useTrendResize } from '../utils/trendDisplay'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { JankMetric, MetricTrendPoint } from '../types/jank'
import {
  buildAxisTooltip,
  buildBaseChartOption,
  buildCategoryXAxis,
  buildValueYAxis,
  readChartTheme,
  getSeriesVisualStyle,
} from '../utils/chartTheme'
import { formatDate } from '../utils/format'
import { buildMetricChartData, pickPrimaryAlgorithm, suspensionDate } from '../utils/jankMetricChart'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

/** 卡顿指标趋势图入参：指标类型与多算法版本时间点。 */
const props = defineProps<{ metric: JankMetric; points: MetricTrendPoint[] }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 响应中去重排序后的全部可用算法版本。 */
const availableAlgorithms = computed(() =>
  [...new Set(props.points.map((point) => point.algorithmVersion).filter(Boolean))].sort(),
)
/** 是否存在需要算法切换器的多算法挂起率场景。 */
const showAlgorithmSwitcher = computed(
  () => props.metric === 'suspension_rate' && availableAlgorithms.value.length > 1,
)
/** 当前选中的展示算法：单算法名或 `'all'`（全部对比）。 */
const selectedAlgorithm = ref<string>('all')

/** 当指标或可用算法集合变化时，挂起率多算法默认选中单一主算法，避免 8 条线同屏过载。 */
watch(
  () => [props.metric, availableAlgorithms.value.join('|')] as const,
  () => {
    if (showAlgorithmSwitcher.value) {
      if (selectedAlgorithm.value !== 'all' && availableAlgorithms.value.includes(selectedAlgorithm.value)) {
        return
      }
      selectedAlgorithm.value = pickPrimaryAlgorithm(props.points) ?? 'all'
    } else {
      selectedAlgorithm.value = 'all'
    }
  },
  { immediate: true },
)

/** 依据当前选中的算法过滤出参与渲染的趋势点，不重发接口请求。 */
const visiblePoints = computed(() => {
  if (!showAlgorithmSwitcher.value || selectedAlgorithm.value === 'all') {
    return props.points
  }
  return props.points.filter((point) => point.algorithmVersion === selectedAlgorithm.value)
})

/** 各算法独立判定缺样。 */
const dataset = computed(() => buildMetricChartData(props.metric, visiblePoints.value))
/** 同一桶的孤立序列共用文字摘要，避免画布内重叠。 */
const observations = computed(() => {
  const { series, buckets } = dataset.value
  const indices = series.map(item => singleIndex(item.data))
  return buckets.flatMap((bucket, index) => {
    if (!indices.includes(index)) return []
    const samples = visiblePoints.value.filter(point => point.bucketStart === bucket && point.validRecords > 0)
    const values = series.filter(item => item.data[index] != null).map(item => item.name + ' ' + item.data[index])
    return [(props.metric === 'fps' ? formatDate(bucket) + ' 本地' : suspensionDate(bucket)) + ' · '
      + samples.map(point => point.algorithmVersion + ' ' + point.validRecords + (props.metric === 'fps' ? ' 条有效记录' : ' 个有效设备日')).join('、')
      + ' · ' + values.join('，')]
  })
})
/** 全空时不绘制占位零点。 */
const available = computed(() => dataset.value.series.some(item => item.data.some(Number.isFinite)))

/** 切换趋势图显示的算法版本或全部对比模式。 */
function selectAlgorithm(mode: string): void {
  selectedAlgorithm.value = mode
  console.debug('[JankMetricTrendChart] 切换趋势算法视图', { metric: props.metric, mode })
}

/** 渲染平均值与分位数趋势，缺失时间桶保持断线；全部对比时用实线/虚线区分算法。 */
function render(): void {
  if (!chart) return
  /** 本轮绘制复用的主题快照。 */
  const theme = readChartTheme()
  const data = dataset.value
  const comparingMultiple = showAlgorithmSwitcher.value && selectedAlgorithm.value === 'all'
  const algoLineTypes = ['solid', 'dashed', 'dotted'] as const
  const series = data.series.map((item, index) => {
    const visual = getSeriesVisualStyle(index)
    const algoIndex = Math.max(0, availableAlgorithms.value.indexOf(item.algorithmVersion))
    const lineType = comparingMultiple ? algoLineTypes[algoIndex % algoLineTypes.length] : visual.lineType
    return {
      name: item.name,
      type: 'line' as const,
      ...observationStyle(item.data),
      symbol: visual.symbol,
      showSymbol: true,
      lineStyle: { width: 2, type: lineType },
      itemStyle: { color: theme.palette[index % theme.palette.length] },
      data: item.data,
    }
  })
  chart.setOption(buildBaseChartOption({
    animationDuration: 340,
    color: [...theme.palette],
    grid: { top: 58, right: props.metric === 'fps' ? 60 : 68, bottom: 36, left: 56 },
    tooltip: buildAxisTooltip(theme),
    legend: {
      type: 'scroll',
      top: 8,
      left: 12,
      right: 12,
      itemWidth: 14,
      itemHeight: 8,
      textStyle: { color: theme.axisLabel, fontSize: theme.axisSize },
    },
    xAxis: buildCategoryXAxis(theme, data.buckets.map(props.metric === 'fps' ? formatDate : suspensionDate)),
    yAxis: buildValueYAxis(theme, {
      name: props.metric === 'fps' ? '帧/秒' : '秒/小时前台时长',
    }),
    series,
  }), true)
  console.debug('[JankMetricTrendChart] 卡顿指标趋势图已渲染', {
    metric: props.metric,
    mode: selectedAlgorithm.value,
    seriesCount: series.length,
  })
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
watch(() => [props.metric, props.points, selectedAlgorithm.value], render, { deep: true })
onBeforeUnmount(() => { chart?.dispose(); chart = null })
</script>

<template>
  <div class="trend-toolbar">
    <p class="subtitle trend-zone">按 UTC 分桶，横轴与提示框显示 {{ metric === 'fps' ? '本地时间' : 'UTC' }}</p>
    <div v-if="showAlgorithmSwitcher" class="algorithm-switcher" role="group" aria-label="趋势算法切换">
      <button
        v-for="algo in availableAlgorithms"
        :key="algo"
        type="button"
        class="algorithm-pill"
        :class="{ 'is-active': selectedAlgorithm === algo }"
        :aria-pressed="selectedAlgorithm === algo ? 'true' : 'false'"
        @click="selectAlgorithm(algo)"
      >
        {{ algo }}
      </button>
      <button
        type="button"
        class="algorithm-pill"
        :class="{ 'is-active': selectedAlgorithm === 'all' }"
        :aria-pressed="selectedAlgorithm === 'all' ? 'true' : 'false'"
        @click="selectAlgorithm('all')"
      >
        全部对比
      </button>
    </div>
  </div>

  <p v-if="!available" class="empty-state">当前范围没有有效观测</p>
  <p v-for="line in observations" :key="line" class="trend-reading">{{ line }}（{{ metric === 'fps' ? '帧/秒' : '秒/小时前台时长' }}）</p>
  <div v-show="available" ref="element" class="chart metric-chart" role="img" :aria-label="`${metric === 'fps' ? 'FPS' : '设备日挂起率'}多算法版本平均值和分位数趋势图`" />
</template>

<style scoped>
.trend-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10) var(--space-14);
  padding: 0 var(--space-20) var(--space-6);
}

.trend-toolbar .trend-zone {
  margin: 0;
  padding: 0;
}

.algorithm-switcher {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-4);
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
}

.algorithm-pill {
  min-height: 26px;
  padding: 0 var(--space-10);
  border: 1px solid transparent;
  border-radius: var(--radius-5);
  background: transparent;
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  font-weight: 500;
  white-space: nowrap;
}

.algorithm-pill:hover {
  color: var(--text-strong);
  background: var(--surface);
}

.algorithm-pill.is-active {
  border-color: var(--primary-border);
  background: var(--surface);
  color: var(--primary);
  font-weight: 600;
  box-shadow: var(--shadow-xs);
}
</style>
