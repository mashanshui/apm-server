<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { ref } from 'vue'
import type { CrashPayload } from '../types/crash'

defineProps<{ crash: CrashPayload | null }>()

/** 原始异常堆栈帧自动换行开关，默认开启以兼容窄屏。 */
const wrapFrames = ref(true)

/** 保留缺失文件名和行号的可读占位。 */
function frameLocation(fileName: string | null | undefined, lineNumber: number | null | undefined): string {
  return `${fileName || '未知文件'}:${lineNumber ?? '?'}`
}
</script>

<template>
  <section class="panel detail-card">
    <div class="panel-header" style="padding: 0 0 var(--space-16)">
      <div>
        <h2>异常链与堆栈</h2>
        <p>展示服务端脱敏后的原始 Crash 内容</p>
      </div>
      <AppButton
        v-if="crash && crash.throwableChain.length > 0"
        type="button"
        class="stack-wrap-toggle"
        :aria-pressed="wrapFrames ? 'true' : 'false'"
        @click="wrapFrames = !wrapFrames"
      >
        {{ wrapFrames ? '关闭换行' : '自动换行' }}
      </AppButton>
    </div>

    <div v-if="!crash || crash.throwableChain.length === 0" class="empty-state" style="min-height: 120px; padding: 0">
      <p>没有可展示的异常链</p>
    </div>
    <div v-else>
      <div v-for="(throwable, throwableIndex) in crash.throwableChain" :key="`${throwable.type}-${throwableIndex}`" class="stack-section">
        <div class="stack-title">
          <h3>{{ throwable.type || '未知异常' }}</h3>
          <span>异常 {{ throwableIndex + 1 }}</span>
        </div>
        <div class="exception-card">
          <div class="exception-head">
            <div class="exception-type">{{ throwable.type || 'UnknownThrowable' }}</div>
            <p class="exception-message">{{ throwable.message || '无异常消息' }}</p>
          </div>
          <ol class="frame-list" :class="{ 'is-nowrap': !wrapFrames }">
            <li
              v-for="(frame, frameIndex) in throwable.frames"
              :key="`${frame.className}-${frame.methodName}-${frameIndex}`"
              class="frame-item"
              :class="{ 'is-app-frame': frame.applicationFrame }"
            >
              <span class="frame-index">{{ frameIndex }}</span>
              <span class="frame-main">
                {{ frame.className }}.{{ frame.methodName }}
                <span class="frame-location">{{ frameLocation(frame.fileName, frame.lineNumber) }}</span>
              </span>
              <span v-if="frame.applicationFrame" class="frame-app">APP</span>
            </li>
          </ol>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.stack-wrap-toggle {
  min-height: 30px;
  padding: 0 var(--space-10);
  font-size: var(--font-size-12);
}

.frame-list.is-nowrap {
  overflow-x: auto;
}

.frame-list.is-nowrap .frame-main {
  white-space: nowrap;
  overflow-wrap: normal;
}

.frame-item.is-app-frame {
  background: var(--success-soft);
}
</style>
