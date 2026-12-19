<script setup lang="ts">
import { reactive, watch, ref } from 'vue'
import type { JankFilterForm } from '../types/jank'
import { fromDateTimeLocal, toDateTimeLocal } from '../utils/format'

const props = withDefaults(
  defineProps<{
    modelValue: JankFilterForm
    overview?: boolean
    loading?: boolean
    showFingerprint?: boolean
  }>(),
  {
    loading: false,
    showFingerprint: true,
  },
)

const emit = defineEmits<{ submit: [filters: JankFilterForm] }>()
const draft = reactive({ ...props.modelValue, from: '', to: '' })

/** 超限时保留草稿。 */
const invalid = ref(false)
/** 路由更新后重置校验与输入。 */
function sync(next: JankFilterForm): void {
  invalid.value = false
  Object.assign(draft, next, {
    from: toDateTimeLocal(next.from),
    to: toDateTimeLocal(next.to),
  })
}

watch(() => props.modelValue, sync, { deep: true, immediate: true })

/** 快捷窗口固定在同一时刻。 */
function quick(hours: number) {
  // 截止时间。
  const now = Date.now()
  emit('submit', {
    ...props.modelValue,
    from: new Date(now - hours * 3600000).toISOString(),
    to: new Date(now).toISOString(),
  })
}
/** 未编辑时间时保留 URL 的秒及毫秒。 */
function submit(): void {
  // 左闭右开窗口。
  const from =
    draft.from === toDateTimeLocal(props.modelValue.from) ? props.modelValue.from : fromDateTimeLocal(draft.from)
  const to = draft.to === toDateTimeLocal(props.modelValue.to) ? props.modelValue.to : fromDateTimeLocal(draft.to)
  // 限制 31 天。
  const span = Date.parse(to) - Date.parse(from)
  invalid.value = !(span > 0 && span <= 31 * 86400000)
  if (invalid.value) return
  emit('submit', {
    from,
    to,
    appVersion: draft.appVersion.trim(),
    channel: draft.channel.trim(),
    environment: draft.environment.trim(),
    osVersion: draft.osVersion.trim(),
    deviceModel: draft.deviceModel.trim(),
    fingerprint: draft.fingerprint.trim(),
    scene: draft.scene.trim(),
    algorithmVersion: draft.algorithmVersion.trim(),
    interval: draft.interval,
  })
}
</script>

<template>
  <form class="panel filter-panel" aria-label="卡顿问题筛选" @submit.prevent="submit">
    <div class="filter-grid">
      <div class="field">
        <label for="jank-from">开始时间</label
        ><input id="jank-from" v-model="draft.from" type="datetime-local" required />
      </div>
      <div class="field">
        <label for="jank-to">结束时间</label
        ><input id="jank-to" v-model="draft.to" type="datetime-local" required />
      </div>
      <div class="field">
        <label for="jank-version">应用版本</label
        ><input id="jank-version" v-model="draft.appVersion" placeholder="例如 3.2.0" />
      </div>
      <div class="field">
        <label for="jank-device">设备型号</label
        ><input id="jank-device" v-model="draft.deviceModel" placeholder="例如 Pixel-8" />
      </div>
      <div class="field">
        <label for="jank-scene">场景</label><input id="jank-scene" v-model="draft.scene" placeholder="例如 feed" />
      </div>
      <div v-if="overview" class="field">
        <label for="jank-interval">趋势粒度</label>
        <select id="jank-interval" v-model="draft.interval">
          <option value="hour">按小时</option>
          <option value="day">按天</option>
        </select>
      </div>
    </div>
    <details>
      <summary>高级筛选</summary>
      <div class="filter-grid">
        <div class="field">
          <label for="jank-channel">渠道</label
          ><input id="jank-channel" v-model="draft.channel" placeholder="例如 official" />
        </div>
        <div class="field">
          <label for="jank-environment">环境</label
          ><input id="jank-environment" v-model="draft.environment" placeholder="例如 production" />
        </div>
        <div class="field">
          <label for="jank-os">Android 版本</label
          ><input id="jank-os" v-model="draft.osVersion" placeholder="例如 16" />
        </div>
        <div class="field">
          <label for="jank-algorithm">算法版本</label
          ><input id="jank-algorithm" v-model="draft.algorithmVersion" placeholder="例如 jank-v1" />
        </div>
        <div v-if="showFingerprint" class="field">
          <label for="jank-fingerprint">问题指纹</label
          ><input id="jank-fingerprint" v-model="draft.fingerprint" placeholder="可选" />
        </div>
      </div>
    </details>
    <p v-if="invalid" role="alert">开始时间须早于结束时间，最长 31 天</p>
    <div class="filter-actions">
      <button v-for="h in [1, 6, 24, 168, 720]" :key="h" type="button" class="link-button" @click="quick(h)">
        近 {{ h > 24 ? h / 24 + ' 天' : h + ' 小时' }}
      </button>
      <button class="button button-primary" type="submit" :disabled="loading">
        {{ loading ? '查询中…' : '应用筛选' }}
      </button>
    </div>
  </form>
</template>
