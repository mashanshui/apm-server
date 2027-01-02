<script setup lang="ts">
import { computed } from 'vue'
import CopyableValue from './CopyableValue.vue'
import type { CrashEventDetailResponse, NativeCurrent } from '../types/crash'
import { buildTombstoneText } from '../utils/nativeTombstone'

/** Native 主现场及所属事件上下文，用于拼装完整 Tombstone 文本。 */
const props = defineProps<{
  /** Native 主崩溃现场。 */
  crash: NativeCurrent
  /** 完整事件详情（可选，用于补充 Build fingerprint、时间与进程信息）。 */
  event?: CrashEventDetailResponse | null
}>()

/** 完整 Bugly / Android 风格 Tombstone 纯文本。 */
const tombstoneText = computed(() => buildTombstoneText(props.crash, props.event))
</script>

<template>
  <section class="panel detail-card diagnostic-card tombstone-card" aria-label="Tombstone">
    <div class="panel-header tombstone-header">
      <div>
        <h2>Tombstone</h2>
        <p>由当前已采集的 Native 现场、设备指纹与回溯帧拼装，寄存器按 Bugly（r0–r30）风格对齐，未采集字段自动省略。</p>
      </div>
      <div class="tombstone-actions">
        <CopyableValue
          button-only
          show-label
          label="Tombstone"
          button-text="复制 Tombstone"
          :value="tombstoneText"
        />
      </div>
    </div>
    <div class="diagnostic-section tombstone-body">
      <pre class="tombstone-pre" tabindex="0">{{ tombstoneText }}</pre>
    </div>
  </section>
</template>

<style scoped>
.tombstone-header {
  align-items: flex-start;
  gap: var(--space-16);
}

.tombstone-actions {
  flex: none;
}

.tombstone-body {
  padding-top: var(--space-14);
}

.tombstone-pre {
  margin: 0;
  padding: var(--space-14) var(--space-16);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-subtle);
  color: var(--native-raw);
  font: var(--font-size-12)/var(--leading-1-65) var(--font-mono);
  white-space: pre;
  overflow-x: auto;
  tab-size: 4;
}

.tombstone-pre:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 2px;
}
</style>
