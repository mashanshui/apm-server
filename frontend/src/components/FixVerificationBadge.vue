<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import { fixLabels, type FixVerification } from '../types/issueTracking'

/** 只显示已解决问题的核验结论。 */
defineProps<{ result?: FixVerification }>()
</script>

<template>
  <AppBadge v-if="result && result.status !== 'NOT_APPLICABLE'" class="verification" :class="result.status">
    {{ fixLabels[result.status] }}
  </AppBadge>
</template>

<style scoped>
.verification { background: var(--neutral-soft); color: var(--text-slate); white-space: nowrap; }
.REOCCURRED { background: var(--regression-bg); color: var(--regression-text); }
.NEEDS_VERIFICATION { background: var(--verification-bg); color: var(--verification-text); }
</style>
