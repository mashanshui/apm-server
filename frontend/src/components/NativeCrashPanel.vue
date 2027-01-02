<script setup lang="ts">
import { computed } from 'vue'
import type { NativeCurrent } from '../types/crash'
import type { DiagnosticPartition } from '../types/crashDiagnostics'
import { summarizeNativeModules } from '../utils/nativeTombstone'
import AppBadge from './common/AppBadge.vue'
import CopyableValue from './CopyableValue.vue'
import JavaThreadStack from './JavaThreadStack.vue'
import NativeFrameList from './NativeFrameList.vue'
import TruncatedId from './TruncatedId.vue'

/** 服务端返回的唯一原始 Native 主现场。 */
const props = defineProps<{
  crash: NativeCurrent
  packageName?: string
  appId?: string
  appVersion?: string
  buildId?: string
  canManage?: boolean
}>()

/** 将原始现场的采集状态和安全原因显示为中文。 */
function collectionText(partition: DiagnosticPartition): string {
  const statuses = { ok: '采集成功', partial: '部分采集', unavailable: '不可用', skipped: '已跳过' }
  const reasons: Record<string, string> = { permission_denied: '权限受限', unsupported: '系统不支持', timeout: '采集超时',
    io_error: '读取失败', memory_pressure: '内存不足', interrupted: '采集被中断', size_limit: '大小受限', count_limit: '数量受限' }
  return `${statuses[partition.status]}${partition.reason ? ` · ${reasons[partition.reason]}` : ''}${partition.truncated ? ' · 已截断' : ''}`
}

/** Java 栈处理状态与采集状态分开展示。 */
function javaState(status: string): string {
  return ({ pending: '等待还原', failed: '还原失败', symbolicated: '已还原', not_applicable: '无帧，不适用还原' } as Record<string, string>)[status] ?? '状态未知'
}

/** 区分等待后台检查与实际缺少 mapping。 */
function javaReason(reason: string): string {
  return ({ native_symbolication_deferred: '等待后台处理', missing_mapping: '缺少匹配的 mapping' } as Record<string, string>)[reason] ?? reason
}

/** 结合主栈还原状态排序后的模块汇总列表。 */
const moduleSummaries = computed(() => summarizeNativeModules(props.crash.modules, props.crash.backtrace.frames))

/** 主栈中存在缺失 SO的业务 .so 数量。 */
const attentionModuleCount = computed(() => moduleSummaries.value.filter(item => item.needsUploadAttention).length)

/** 主栈中已还原的模块数量。 */
const symbolicatedModuleCount = computed(() => moduleSummaries.value.filter(item => item.mainFrameCount > 0 && item.symbolicatedCount > 0 && item.missingSoCount === 0 && item.failedCount === 0).length)
</script>

<template>
  <section class="panel detail-card native-crash" aria-label="Native 崩溃现场">
    <div class="panel-header" style="padding: 0 0 var(--space-16)"><div><h2>Native 崩溃现场</h2><p>保留原始地址与采集状态；每帧展示独立还原结果和实际来源。</p></div></div>
    <h3>崩溃线程回溯 <small>{{ collectionText(crash.backtrace) }}</small></h3>
    <NativeFrameList :frames="crash.backtrace.frames" :modules="crash.modules" />

    <details v-if="moduleSummaries.length" class="native-modules-disclosure">
      <summary class="native-modules-summary">
        <span class="native-modules-title">
          <strong>涉及模块</strong>
          <span class="native-modules-count">共 {{ moduleSummaries.length }} 个</span>
          <AppBadge v-if="attentionModuleCount > 0" tone="warning">{{ attentionModuleCount }} 个待上传 SO</AppBadge>
          <AppBadge v-else-if="symbolicatedModuleCount > 0" tone="success">主栈已还原 {{ symbolicatedModuleCount }} 个</AppBadge>
        </span>
        <span class="native-modules-toggle">展开 / 收起</span>
      </summary>
      <div class="native-modules-body">
        <table class="native-modules-table">
          <thead>
            <tr>
              <th>模块</th>
              <th>主栈状态</th>
              <th>ABI</th>
              <th>ELF Build ID</th>
              <th v-if="canManage && appId && appVersion">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in moduleSummaries" :key="item.module.id" :class="{ 'is-secondary-module': item.systemLike || item.mainFrameCount === 0 }">
              <td class="native-module-name-cell">
                <strong class="native-module-name">{{ item.module.name }}</strong>
                <span v-if="item.module.path" class="native-module-path">{{ item.module.path }}</span>
              </td>
              <td>
                <AppBadge :tone="item.statusTone" single-line>{{ item.statusLabel }}</AppBadge>
              </td>
              <td class="native-module-abi">{{ item.module.abi }}</td>
              <td>
                <span class="native-module-build">
                  <template v-if="item.module.elfBuildId">
                    <TruncatedId :value="item.module.elfBuildId" class="native-build-id" />
                    <CopyableValue button-only label="ELF Build ID" :value="item.module.elfBuildId" />
                  </template>
                  <span v-else class="native-build-unknown">未知</span>
                </span>
              </td>
              <td v-if="canManage && appId && appVersion" class="native-module-action-cell">
                <RouterLink
                  class="button native-module-action"
                  :class="{ 'button-quiet': !item.needsUploadAttention }"
                  :to="{ name: 'app-symbols', params: { appId }, query: { type: 'NATIVE_SO', appVersion, ...(item.module.elfBuildId ? { targetAbi: item.module.abi, targetElfBuildId: item.module.elfBuildId } : {}) } }"
                >{{ item.module.elfBuildId ? '上传此模块 SO' : '身份未知 · 管理此版本 SO' }}</RouterLink>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </details>
    <p v-else class="native-empty native-modules-empty">没有可取得的模块信息。</p>

    <template v-if="crash.javaStack">
      <h3>关联的 Java 栈 <small>{{ collectionText(crash.javaStack) }}</small></h3>
      <p>Java 栈状态：{{ javaState(crash.javaStack.symbolicationStatus) }}<template v-if="crash.javaStack.symbolicationReason"> · {{ javaReason(crash.javaStack.symbolicationReason) }}</template></p>
      <p v-if="crash.javaStack.source">mapping revision {{ crash.javaStack.source.revision }}</p>
      <p v-if="!crash.javaStack.stack.content.length" class="native-empty">没有可可靠关联的 Java 堆栈帧。</p>
      <JavaThreadStack v-else :stack="crash.javaStack.stack" :raw-frames="crash.javaStack.rawFrames" :package-name="packageName" />
      <RouterLink v-if="canManage && appId && appVersion && crash.javaStack.symbolicationStatus !== 'symbolicated'" class="button" :to="{ name: 'app-symbols', params: { appId }, query: { type: 'MAPPING', appVersion, ...(buildId ? { buildId } : {}) } }">上传此版本 mapping</RouterLink>
    </template>
  </section>
</template>

<style scoped>
.native-crash h3 { margin: var(--space-22) 0 var(--space-10); }
.native-crash h3 small { font-size: var(--font-size-12); color: var(--text-secondary); font-weight: normal; }
.native-empty { color: var(--text-secondary); margin: var(--space-8) 0 0; }
.native-modules-empty { margin-top: var(--space-18); }

.native-modules-disclosure {
  margin-top: var(--space-18);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
}
.native-modules-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-10);
  padding: var(--space-11) var(--space-14);
  cursor: pointer;
  list-style: none;
  background: var(--surface-soft);
  border-radius: var(--radius-md);
}
.native-modules-summary::-webkit-details-marker { display: none; }
.native-modules-disclosure[open] .native-modules-summary {
  border-bottom: 1px solid var(--line);
  border-bottom-left-radius: 0;
  border-bottom-right-radius: 0;
}
.native-modules-summary:focus-visible { outline: 2px solid var(--primary); outline-offset: -2px; }
.native-modules-title {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-8);
  color: var(--text-strong);
  font-size: var(--font-size-13);
}
.native-modules-count {
  color: var(--muted);
  font-size: var(--font-size-12);
  font-weight: 400;
  font-variant-numeric: tabular-nums;
}
.native-modules-toggle {
  color: var(--primary);
  font-size: var(--font-size-12);
  font-weight: 600;
  white-space: nowrap;
}
.native-modules-body {
  overflow-x: auto;
}
.native-modules-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-12-5);
}
.native-modules-table th,
.native-modules-table td {
  padding: var(--space-9) var(--space-12);
  border-bottom: 1px solid var(--detail-line);
  text-align: left;
  vertical-align: middle;
}
.native-modules-table tbody tr:last-child td { border-bottom: 0; }
.native-modules-table tbody tr:hover { background: var(--row-hover); }
.native-modules-table th {
  background: var(--surface-soft);
  color: var(--muted);
  font-size: var(--font-size-11-5);
  font-weight: 600;
  white-space: nowrap;
}
.native-modules-table tr.is-secondary-module .native-module-name {
  color: var(--text-secondary);
  font-weight: 500;
}
.native-module-name-cell { min-width: 160px; }
.native-module-name {
  display: block;
  color: var(--text-strong);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  overflow-wrap: anywhere;
}
.native-module-path {
  display: block;
  margin-top: var(--space-2);
  color: var(--muted);
  font-size: var(--font-size-11);
  overflow-wrap: anywhere;
}
.native-module-abi {
  white-space: nowrap;
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
}
.native-module-build {
  display: inline-flex;
  align-items: center;
  gap: var(--space-6);
  min-width: 0;
  max-width: 100%;
}
.native-build-id { max-width: 220px; }
.native-build-unknown { color: var(--muted); font-size: var(--font-size-12); }
.native-module-action-cell { white-space: nowrap; }
.native-module-action {
  min-height: var(--control-xs);
  padding: 0 var(--space-10);
  font-size: var(--font-size-12);
}
</style>
