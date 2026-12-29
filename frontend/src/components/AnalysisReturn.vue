<script setup lang="ts">
import AppButton from './common/AppButton.vue'
/** 来源限定在相同应用，其他入口保留各模块原有返回规则。 */
defineProps<{ appId: string }>()

/** 仅识别路由器记录的上一页，禁止从查询串指定任意返回地址。 */
function fromAnalysis(appId: string) {
  return history.state?.back?.split('?')[0] === '/apps/' + encodeURIComponent(appId) + '/user-analysis'
}

/** 复用用户分析所在的历史条目及其非敏感筛选。 */
function goBack() {
  history.back()
}
</script>

<template>
  <AppButton v-if="fromAnalysis(appId)" type="button" @click="goBack">返回用户分析</AppButton>
  <slot v-else />
</template>
