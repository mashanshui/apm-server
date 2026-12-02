<script setup lang="ts">
import AppLayout from '../components/AppLayout.vue'
</script>

<template>
  <AppLayout>
    <section class="panel not-found-state">
      <div class="empty-app-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="9" />
          <path d="M9.5 9.5l5 5M14.5 9.5l-5 5" />
        </svg>
      </div>
      <h1>页面不存在</h1>
      <p>这个地址没有对应的工作区页面。</p>
      <RouterLink class="button button-primary" :to="{ name: 'apps' }">返回我的应用</RouterLink>
    </section>
  </AppLayout>
</template>
