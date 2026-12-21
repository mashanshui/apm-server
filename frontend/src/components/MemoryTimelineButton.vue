<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { prepareTarget } from '../api/userAnalysis'

/** 仅取当前已授权样本，历史堆的身份属于报告接收进程。 */
const props = defineProps<{ appId: string; anchor: string; device?: string | null; process?: string | null; historical?: boolean }>()
/** 路由对象。 */
const router = useRouter()
/** 两项均有效才允许组合查询。 */
const valid = computed(() => /^[a-f0-9]{64}$/i.test(props.device ?? '')
  && /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/i.test(props.process ?? '')
  && Number.isFinite(Date.parse(props.anchor)))
/** 路由中只放应用，跳转未完成时撤销预填。 */
async function open() {
  if (!valid.value) return
  /** 仅撤销本次预填。 */
  const cancel = prepareTarget({ appId: props.appId, occurredAt: props.anchor, deviceId: props.device!,
    processId: props.process!, historical: !!props.historical })
  try {
    const failure = await router.push({ name: 'user-analysis', params: { appId: props.appId } })
    if (failure || router.currentRoute.value.name !== 'user-analysis') cancel()
  } catch {
    cancel()
    console.warn('[内存] 时间线跳转失败')
  }
}
</script>
<template>
  <button class="link-button" type="button" :disabled="!valid" @click="open">
    {{ valid ? historical ? '查看报告接收进程时间线' : '查看同进程时间线' : '缺少有效设备或进程身份' }}
  </button>
</template>
