<script setup lang="ts">
import { computed } from 'vue'

/** 单个快捷时间预设配置。 */
export interface TimeRangePreset {
  /** 预设唯一键，例如 24h / 7d / 30d。 */
  key: string
  /** 按钮展示文案。 */
  label: string
  /** 预设覆盖的小时数。 */
  hours: number
}

/** 允许的跨度匹配容差（毫秒），兼容 datetime-local 分钟级取整与页面停留耗时。 */
const DURATION_TOLERANCE_MS = 120_000
/** 允许的结束时间距当前时间偏差（毫秒），超过则视为历史自定义区间。 */
const END_RECENCY_TOLERANCE_MS = 10 * 60 * 1000

const props = withDefaults(defineProps<{
  /** 当前已选起始时间（支持 ISO 字符串或 datetime-local 字符串）。 */
  from?: string
  /** 当前已选结束时间（支持 ISO 字符串或 datetime-local 字符串）。 */
  to?: string
  /** 自定义预设列表，缺省时使用 24 小时 / 7 天 / 30 天。 */
  presets?: TimeRangePreset[]
  /** 控件组无障碍标签。 */
  ariaLabel?: string
  /** 禁用状态（例如请求加载中）。 */
  disabled?: boolean
  /** 外部显式指定的激活预设键；传入后优先使用该值。 */
  activePreset?: string | null
}>(), {
  from: '',
  to: '',
  presets: () => [
    { key: '24h', label: '最近 24 小时', hours: 24 },
    { key: '7d', label: '最近 7 天', hours: 24 * 7 },
    { key: '30d', label: '最近 30 天', hours: 24 * 30 },
  ],
  ariaLabel: '快捷时间范围',
  disabled: false,
  activePreset: undefined,
})

const emit = defineEmits<{
  /** 用户点击某个快捷时间预设时触发，返回精确 ISO 起止时间与预设信息。 */
  select: [payload: { key: string; hours: number; from: string; to: string }]
}>()

/** 解析输入时间字符串为时间戳毫秒值，非法字符串返回 NaN。 */
function parseTimeMs(value: string): number {
  if (!value) return Number.NaN
  return new Date(value).getTime()
}

/** 根据当前起止时间计算匹配的激活预设键，不匹配任何预设时返回 null。 */
const resolvedActiveKey = computed<string | null>(() => {
  if (props.activePreset !== undefined) {
    return props.activePreset
  }
  const startMs = parseTimeMs(props.from)
  const endMs = parseTimeMs(props.to)
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs) || endMs <= startMs) {
    return null
  }
  const nowMs = Date.now()
  if (Math.abs(nowMs - endMs) > END_RECENCY_TOLERANCE_MS) {
    return null
  }
  const spanMs = endMs - startMs
  const matched = props.presets.find((preset) => {
    const expectedMs = preset.hours * 3_600_000
    return Math.abs(spanMs - expectedMs) <= DURATION_TOLERANCE_MS
  })
  return matched ? matched.key : null
})

/** 点击快捷预设时计算以当前时刻为终点的 ISO 时间窗并通知父组件。 */
function handleSelect(preset: TimeRangePreset): void {
  if (props.disabled) return
  const end = new Date()
  const start = new Date(end.getTime() - preset.hours * 3_600_000)
  const payload = {
    key: preset.key,
    hours: preset.hours,
    from: start.toISOString(),
    to: end.toISOString(),
  }
  console.debug('[TimeRangeBar] 切换快捷时间范围', { key: preset.key, hours: preset.hours })
  emit('select', payload)
}
</script>

<template>
  <div class="time-range-bar" role="group" :aria-label="props.ariaLabel">
    <button
      v-for="preset in props.presets"
      :key="preset.key"
      type="button"
      class="time-range-pill"
      :class="{ 'is-active': resolvedActiveKey === preset.key }"
      :aria-pressed="resolvedActiveKey === preset.key ? 'true' : 'false'"
      :disabled="props.disabled"
      @click="handleSelect(preset)"
    >
      {{ preset.label }}
    </button>
  </div>
</template>

<style scoped>
.time-range-bar {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-4);
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
}

.time-range-pill {
  min-height: calc(var(--control-md) - 8px);
  padding: 0 var(--space-11);
  border: 1px solid transparent;
  border-radius: var(--radius-5);
  background: transparent;
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  font-weight: 500;
  white-space: nowrap;
  transition: background-color 120ms ease, color 120ms ease, border-color 120ms ease;
}

.time-range-pill:hover:not(:disabled) {
  color: var(--text-strong);
  background: var(--surface);
}

.time-range-pill.is-active {
  border-color: var(--primary-border);
  background: var(--surface);
  color: var(--primary);
  font-weight: 600;
  box-shadow: var(--shadow-xs);
}

.time-range-pill:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 1px;
}

.time-range-pill:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}
</style>
