<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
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
/** 密码明文显隐状态。 */
const showPassword = ref(false)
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
                <stop offset="0%" stop-color="var(--auth-chart)" stop-opacity="0.28" />
                <stop offset="100%" stop-color="var(--auth-chart)" stop-opacity="0" />
              </linearGradient>
            </defs>
            <line x1="0" y1="20" x2="420" y2="20" stroke="var(--auth-chart-grid)" stroke-dasharray="3 4" />
            <line x1="0" y1="48" x2="420" y2="48" stroke="var(--auth-chart-grid)" stroke-dasharray="3 4" />
            <path d="M0 58 C42 56, 62 46, 98 48 C134 50, 152 24, 186 26 C218 28, 240 44, 276 38 C312 32, 336 14, 368 20 C392 24, 406 30, 420 28 L420 76 L0 76 Z" fill="url(#apm-wave-fill)" />
            <path d="M0 58 C42 56, 62 46, 98 48 C134 50, 152 24, 186 26 C218 28, 240 44, 276 38 C312 32, 336 14, 368 20 C392 24, 406 30, 420 28" stroke="var(--auth-chart)" stroke-width="2" stroke-linecap="round" />
            <circle cx="186" cy="26" r="3.5" fill="var(--auth-bg)" stroke="var(--auth-chart)" stroke-width="2" />
            <circle cx="368" cy="20" r="3.5" fill="var(--auth-bg)" stroke="var(--auth-success)" stroke-width="2" />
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
            <div class="password-input-wrap">
              <input
                id="password"
                v-model="password"
                autocomplete="current-password"
                :type="showPassword ? 'text' : 'password'"
                placeholder="请输入密码"
                :disabled="submitted"
                required
              >
              <button
                type="button"
                class="password-toggle-btn"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                :aria-pressed="showPassword ? 'true' : 'false'"
                :disabled="submitted"
                @click="showPassword = !showPassword"
              >
                <svg v-if="showPassword" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M17.94 17.94A10.94 10.94 0 0 1 12 20c-7 0-11-8-11-8a21.77 21.77 0 0 1 5.06-5.94" />
                  <path d="M9.9 4.24A10.94 10.94 0 0 1 12 4c7 0 11 8 11 8a21.77 21.77 0 0 1-3.17 4.49" />
                  <path d="M14.12 14.12a3 3 0 1 1-4.24-4.24" />
                  <line x1="1" y1="1" x2="23" y2="23" />
                </svg>
                <svg v-else width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8Z" />
                  <circle cx="12" cy="12" r="3" />
                </svg>
              </button>
            </div>
          </div>
          <AppButton variant="primary" class="button-wide" type="submit" :disabled="submitted">
            <span v-if="submitted" class="button-spinner" aria-hidden="true"></span>
            {{ submitted ? '正在登录…' : '登录' }}
          </AppButton>
        </form>
        <p class="auth-footnote">需要访问权限？请联系你的平台管理员。</p>
      </div>
    </section>
  </main>
</template>

<style scoped>
.password-input-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.password-input-wrap input {
  padding-right: var(--space-40);
}

.password-toggle-btn {
  position: absolute;
  right: 4px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: var(--radius-4);
  background: transparent;
  color: var(--muted);
  transition: color 120ms ease, background-color 120ms ease;
}

.password-toggle-btn:hover:not(:disabled) {
  color: var(--text-strong);
  background: var(--surface-soft);
}

.password-toggle-btn:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 1px;
}

.password-toggle-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
</style>
