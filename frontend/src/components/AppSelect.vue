<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'

/** 单个下拉选项定义。 */
export interface SelectOption {
  /** 选项值。 */
  value: string | number
  /** 展示文本。 */
  label: string
  /** 是否禁用该选项。 */
  disabled?: boolean
}

/** 组件输入属性。 */
const props = withDefaults(defineProps<{
  /** 当前选中值。 */
  modelValue?: string | number
  /** 候选项列表。 */
  options: SelectOption[]
  /** 触发器 DOM id，用于关联 label[for]。 */
  id?: string
  /** 无障碍标签。 */
  ariaLabel?: string
  /** 无匹配项时的占位文案。 */
  placeholder?: string
  /** 是否禁用整个下拉框。 */
  disabled?: boolean
  /** 控件尺寸：xs(32px) / sm(34px) / md(36px) / lg(38px)。 */
  size?: 'xs' | 'sm' | 'md' | 'lg'
}>(), {
  modelValue: '',
  id: undefined,
  ariaLabel: undefined,
  placeholder: '请选择',
  disabled: false,
  size: 'lg',
})

/** 组件事件定义。 */
const emit = defineEmits<{
  /** 双向绑定值更新。 */
  'update:modelValue': [value: string | number]
  /** 选中项变化通知。 */
  change: [value: string | number]
}>()

/** 下拉框是否处于展开状态。 */
const open = ref(false)
/** 键盘导航当前高亮索引。 */
const activeIndex = ref(-1)
/** 触发按钮 DOM 引用。 */
const triggerRef = ref<HTMLButtonElement | null>(null)
/** 悬浮菜单 DOM 引用。 */
const menuRef = ref<HTMLDivElement | null>(null)
/** 悬浮菜单定位样式。 */
const menuStyle = ref<Record<string, string>>({})
/** 唯一 listbox ID，用于 aria-controls。 */
const listboxId = `app-select-list-${Math.random().toString(36).slice(2, 9)}`

/** 当前选中的选项对象。 */
const selectedOption = computed(() =>
  props.options.find((opt) => String(opt.value) === String(props.modelValue)),
)

/** 触发按钮展示文案。 */
const displayLabel = computed(() => selectedOption.value?.label ?? props.placeholder)

/** 计算悬浮菜单在视口中的固定位置，空间不足时自动向上展开。 */
function updatePosition() {
  const trigger = triggerRef.value
  if (!trigger) return
  const rect = trigger.getBoundingClientRect()
  const estimatedHeight = Math.min(props.options.length * 34 + 12, 268)
  const spaceBelow = window.innerHeight - rect.bottom - 8
  const spaceAbove = rect.top - 8
  const openUpward = spaceBelow < estimatedHeight && spaceAbove > spaceBelow
  const width = Math.max(rect.width, 128)
  const left = Math.min(rect.left, Math.max(8, window.innerWidth - width - 8))

  menuStyle.value = openUpward
    ? {
        position: 'fixed',
        left: `${left}px`,
        bottom: `${window.innerHeight - rect.top + 6}px`,
        minWidth: `${width}px`,
        maxWidth: `${Math.min(window.innerWidth - 16, Math.max(width, 320))}px`,
      }
    : {
        position: 'fixed',
        left: `${left}px`,
        top: `${rect.bottom + 6}px`,
        minWidth: `${width}px`,
        maxWidth: `${Math.min(window.innerWidth - 16, Math.max(width, 320))}px`,
      }
}

/** 打开下拉菜单并定位当前选中项。 */
async function openMenu() {
  if (props.disabled || open.value) return
  open.value = true
  const currentIdx = props.options.findIndex((opt) => String(opt.value) === String(props.modelValue))
  activeIndex.value = currentIdx >= 0 ? currentIdx : props.options.findIndex((opt) => !opt.disabled)
  updatePosition()
  await nextTick()
  updatePosition()
  window.addEventListener('pointerdown', handleOutsidePointerDown, true)
  window.addEventListener('resize', updatePosition)
  window.addEventListener('scroll', handleWindowScroll, true)
}

/** 关闭下拉菜单并清理全局监听。 */
function closeMenu(restoreFocus = false) {
  if (!open.value) return
  open.value = false
  activeIndex.value = -1
  window.removeEventListener('pointerdown', handleOutsidePointerDown, true)
  window.removeEventListener('resize', updatePosition)
  window.removeEventListener('scroll', handleWindowScroll, true)
  if (restoreFocus) triggerRef.value?.focus()
}

/** 切换下拉菜单展开状态。 */
function toggleMenu() {
  if (open.value) closeMenu()
  else void openMenu()
}

/** 选中指定选项并通知父组件。 */
function selectOption(option: SelectOption) {
  if (option.disabled || props.disabled) return
  const changed = String(option.value) !== String(props.modelValue)
  emit('update:modelValue', option.value)
  if (changed) {
    console.info('[下拉选择] 切换选项', { label: props.ariaLabel || props.id || 'select', value: option.value })
    emit('change', option.value)
  }
  closeMenu(true)
}

/** 处理隐藏原生 select 的变更事件（用于表单集成与既有自动化测试兼容）。 */
function handleNativeChange(event: Event) {
  const select = event.target as HTMLSelectElement
  const matched = props.options.find((opt) => String(opt.value) === select.value)
  const nextValue = matched ? matched.value : select.value
  emit('update:modelValue', nextValue)
  emit('change', nextValue)
  console.info('[下拉选择] 同步选择变更', { label: props.ariaLabel || props.id || 'select', value: nextValue })
}

/** 点击组件外部区域时关闭菜单。 */
function handleOutsidePointerDown(event: PointerEvent) {
  const target = event.target as Node | null
  if (!target) return
  if (triggerRef.value?.contains(target) || menuRef.value?.contains(target)) return
  closeMenu()
}

/** 页面滚动时若不是菜单内部滚动则同步位置或关闭。 */
function handleWindowScroll(event: Event) {
  const target = event.target as Node | null
  if (target && menuRef.value?.contains(target)) return
  updatePosition()
}

/** 键盘上下移动高亮项。 */
function moveActive(step: 1 | -1) {
  const count = props.options.length
  if (!count) return
  let idx = activeIndex.value
  for (let i = 0; i < count; i++) {
    idx = (idx + step + count) % count
    if (!props.options[idx].disabled) {
      activeIndex.value = idx
      return
    }
  }
}

/** 处理触发按钮上的键盘导航。 */
function handleKeydown(event: KeyboardEvent) {
  if (props.disabled) return
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    if (!open.value) void openMenu()
    else moveActive(1)
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    if (!open.value) void openMenu()
    else moveActive(-1)
  } else if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    if (!open.value) {
      void openMenu()
    } else if (activeIndex.value >= 0 && props.options[activeIndex.value]) {
      selectOption(props.options[activeIndex.value])
    }
  } else if (event.key === 'Escape') {
    if (open.value) {
      event.preventDefault()
      closeMenu(true)
    }
  } else if (event.key === 'Tab') {
    closeMenu()
  }
}

watch(() => props.disabled, (disabled) => {
  if (disabled) closeMenu()
})

onBeforeUnmount(() => closeMenu())
</script>

<template>
  <div class="app-select" :class="[`app-select-${size}`, { 'is-open': open, 'is-disabled': disabled }]">
    <select
      class="app-select-native"
      tabindex="-1"
      aria-hidden="true"
      :aria-label="ariaLabel"
      :value="modelValue"
      :disabled="disabled"
      @change="handleNativeChange"
    >
      <option
        v-for="opt in options"
        :key="String(opt.value)"
        :value="opt.value"
        :disabled="opt.disabled"
      >
        {{ opt.label }}
      </option>
    </select>
    <button
      :id="id"
      ref="triggerRef"
      type="button"
      class="app-select-trigger"
      role="combobox"
      aria-haspopup="listbox"
      :aria-label="ariaLabel"
      :aria-expanded="open"
      :aria-controls="listboxId"
      :disabled="disabled"
      @click="toggleMenu"
      @keydown="handleKeydown"
    >
      <span class="app-select-label" :class="{ 'is-placeholder': !selectedOption }">{{ displayLabel }}</span>
      <svg
        class="app-select-chevron"
        width="14"
        height="14"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
        stroke-linejoin="round"
        aria-hidden="true"
      >
        <path d="m6 9 6 6 6-6" />
      </svg>
    </button>
    <Teleport to="body">
      <div
        v-if="open"
        :id="listboxId"
        ref="menuRef"
        class="app-select-menu"
        role="listbox"
        :aria-label="ariaLabel"
        :style="menuStyle"
      >
        <button
          v-for="(opt, idx) in options"
          :key="String(opt.value)"
          type="button"
          class="app-select-option"
          role="option"
          :aria-selected="String(opt.value) === String(modelValue)"
          :class="{
            'is-selected': String(opt.value) === String(modelValue),
            'is-active': idx === activeIndex,
          }"
          :disabled="opt.disabled"
          @mouseenter="activeIndex = idx"
          @click="selectOption(opt)"
        >
          <span class="app-select-option-label">{{ opt.label }}</span>
          <svg
            v-if="String(opt.value) === String(modelValue)"
            class="app-select-check"
            width="14"
            height="14"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2.4"
            stroke-linecap="round"
            stroke-linejoin="round"
            aria-hidden="true"
          >
            <path d="M20 6 9 17l-5-5" />
          </svg>
        </button>
      </div>
    </Teleport>
  </div>
</template>
