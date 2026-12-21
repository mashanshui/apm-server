<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { RouterView, useRoute } from 'vue-router'
import { useSessionStore } from './stores/session'
import { clearMemorySources } from './utils/memorySource'
import { prepareTarget } from './api/userAnalysis'

/** 限定失权反馈的应用和分析路由。 */
const route = useRoute()
/** 注销仍由原有会话流程跳转。 */
const session = useSessionStore()
/** 卸载整页使各个独立读取和剪贴板监听同时失效。 */
const denied = ref(false)

/** 清除会话内来源和待消费身份，其他应用与非分析页不受影响。 */
function invalidate(event?: Event) {
  if (event && (event as CustomEvent<string>).detail !== encodeURIComponent(String(route.params.appId))) return
  if (!/^(crash-|anr-|jank-|memory-|user-analysis$)/.test(String(route.name))) return
  prepareTarget()
  clearMemorySources()
  denied.value = true
  console.warn('[分析页面] 当前应用访问已失效')
}

window.addEventListener('apm:analysis-denied', invalidate)
onBeforeUnmount(() => window.removeEventListener('apm:analysis-denied', invalidate))
watch(() => session.isAuthenticated, authenticated => {
  if (!authenticated) invalidate()
}, { flush: 'sync' })
watch(() => route.fullPath, () => { denied.value = false })
</script>

<template>
  <main v-if="denied" class="empty-state" role="alert">
    <template v-if="session.isAuthenticated">当前应用访问权限已失效。<RouterLink to="/apps">返回应用列表</RouterLink></template>
    <template v-else>登录状态已失效，请重新登录。</template>
  </main>
  <RouterView v-else />
</template>
