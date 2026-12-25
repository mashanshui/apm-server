<script setup lang="ts">
import { fixLabels, type FixVerification } from '../types/issueTracking'

/** 只显示已解决问题的核验结论。 */
defineProps<{ result?: FixVerification }>()
</script>

<template>
  <span v-if="result && result.status !== 'NOT_APPLICABLE'" class="badge verification" :class="result.status">
    {{ fixLabels[result.status] }}
  </span>
</template>

<style scoped>
.verification { background: #eef2f6; color: #475569; white-space: nowrap; }
.REOCCURRED { background: #fee2e2; color: #991b1b; }
.NEEDS_VERIFICATION { background: #fef3c7; color: #92400e; }
</style>
