<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import { useSessionStore } from '../stores/session'
import { safeRedirect } from '../utils/navigation'

/** 当前路由对象，用于读取过期标记与登录回跳目标。 */
const route = useRoute()
/** 路由器实例，用于登录成功后安全跳转。 */
const router = useRouter()
/** 会话状态仓库。 */
const session = useSessionStore()
/** 工作邮箱输入值。 */
const email = ref('')
/** 密码输入值。 */
const password = ref('')
/** 表单级本地错误提示。 */
const localError = ref<string | null>(null)
/** 登录提交中的禁用与加载状态。 */
const submitted = ref(false)

/** 是否由会话失效跳转回登录页。 */
const expired = computed(() => route.query.expired === '1')
/** 统一展示本地校验或服务端返回的错误文案。 */
const errorMessage = computed(() => localError.value || session.error)

/** 校验凭据并发起登录，成功后跳转至受控站内目标。 */
async function submit() {
  submitted.value = true
  localError.value = null
  if (!email.value.trim() || !password.value) {
    localError.value = '请输入邮箱和密码'
    submitted.value = false
    return
  }
  try {
    await session.login(email.value, password.value)
    /** 经过站内安全校验后的回跳路径。 */
    const target = safeRedirect(route.query.redirect)
    console.info('[LoginView] 登录成功，准备跳转工作区', { target })
    await router.push(target)
  } catch (error) {
    console.warn('[LoginView] 登录失败')
    if (!(error instanceof ApiError)) {
      localError.value = '登录失败，请稍后重试'
    }
  } finally {
    submitted.value = false
  }
}
</script>

<template>
  <main class="auth-shell">
    <section class="auth-intro">
      <RouterLink class="brand auth-brand" :to="{ name: 'login' }">
        <span class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M3 13h4l2.5-6 4 11 2.5-5H21" />
          </svg>
        </span>
        <span class="brand-copy">
          <strong>Android APM</strong>
          <span>可观测性控制台</span>
        </span>
      </RouterLink>

      <div class="auth-intro-copy">
        <h1>让每一次崩溃，都能找到答案。</h1>
        <p>从稳定性趋势、主线程调度时序到脱敏原始堆栈，在一个清晰克制的工程工作台里完成移动应用排障。</p>

        <div class="auth-telemetry-preview" aria-hidden="true">
          <div class="auth-telemetry-head">
            <span>crash · anr · jank · memory</span>
            <span class="auth-telemetry-live"><i />telemetry ready</span>
          </div>
          <svg class="auth-telemetry-svg" viewBox="0 0 420 76" fill="none">
            <defs>
              <linearGradient id="apm-wave-fill" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stop-color="#38bdf8" stop-opacity="0.28" />
                <stop offset="100%" stop-color="#38bdf8" stop-opacity="0" />
              </linearGradient>
            </defs>
            <line x1="0" y1="20" x2="420" y2="20" stroke="rgba(148,163,184,0.14)" stroke-dasharray="3 4" />
            <line x1="0" y1="48" x2="420" y2="48" stroke="rgba(148,163,184,0.14)" stroke-dasharray="3 4" />
            <path d="M0 58 C42 56, 62 46, 98 48 C134 50, 152 24, 186 26 C218 28, 240 44, 276 38 C312 32, 336 14, 368 20 C392 24, 406 30, 420 28 L420 76 L0 76 Z" fill="url(#apm-wave-fill)" />
            <path d="M0 58 C42 56, 62 46, 98 48 C134 50, 152 24, 186 26 C218 28, 240 44, 276 38 C312 32, 336 14, 368 20 C392 24, 406 30, 420 28" stroke="#38bdf8" stroke-width="2" stroke-linecap="round" />
            <circle cx="186" cy="26" r="3.5" fill="#0d1520" stroke="#38bdf8" stroke-width="2" />
            <circle cx="368" cy="20" r="3.5" fill="#0d1520" stroke="#4ade80" stroke-width="2" />
          </svg>
        </div>
      </div>

      <div class="auth-points" aria-label="平台能力">
        <span><i class="auth-point-dot" aria-hidden="true" />Crash、ANR、卡顿与内存峰值统一观测</span>
        <span><i class="auth-point-dot" aria-hidden="true" />脱敏堆栈还原、调度时序与采样火焰图下钻</span>
        <span><i class="auth-point-dot" aria-hidden="true" />应用级成员权限隔离与安全会话管理</span>
      </div>
    </section>

    <section class="auth-card-wrap">
      <div class="auth-card panel">
        <div class="auth-card-heading">
          <h2>登录控制台</h2>
          <p>使用你的工作邮箱继续。</p>
        </div>

        <div v-if="expired" class="notice notice-info" role="status">登录状态已过期，请重新登录。</div>
        <div v-if="errorMessage" class="form-alert" role="alert">{{ errorMessage }}</div>

        <form class="auth-form" @submit.prevent="submit">
          <div class="field">
            <label for="email">工作邮箱</label>
            <input
              id="email"
              v-model="email"
              autocomplete="username"
              type="text" inputmode="email" pattern="\s*[^\s@]+@[^\s@]+\s*"
              placeholder="you@company.com"
              :disabled="submitted"
              required
            >
          </div>
          <div class="field">
            <div class="field-label-row">
              <label for="password">密码</label>
            </div>
            <input
              id="password"
              v-model="password"
              autocomplete="current-password"
              type="password"
              placeholder="请输入密码"
              :disabled="submitted"
              required
            >
          </div>
          <button class="button button-primary button-wide" type="submit" :disabled="submitted">
            <span v-if="submitted" class="button-spinner" aria-hidden="true"></span>
            {{ submitted ? '正在登录…' : '登录' }}
          </button>
        </form>
        <p class="auth-footnote">需要访问权限？请联系你的平台管理员。</p>
      </div>
    </section>
  </main>
</template>
