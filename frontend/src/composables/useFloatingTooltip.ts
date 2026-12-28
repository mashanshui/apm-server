import { nextTick, onBeforeUnmount, ref, type Ref } from 'vue'

/** 气泡与视口边缘的安全间距（像素）。 */
const EDGE_PADDING = 12
/** 气泡与触发元素之间的垂直间距（含指向箭头高度，像素）。 */
const TOOLTIP_GAP = 8
/** 指向箭头距离气泡左右边缘的最小偏移量（像素）。 */
const ARROW_MARGIN = 12
/** 全局递增序号，用于生成唯一的无障碍 tooltip 标识。 */
let tooltipSequence = 0

/** 顶层悬浮气泡返回控制句柄。 */
export interface FloatingTooltipHandle {
  /** 气泡元素唯一 ID。 */
  tooltipId: string
  /** 触发元素 DOM 引用。 */
  triggerRef: Ref<HTMLElement | null>
  /** 顶层气泡 DOM 引用。 */
  tooltipRef: Ref<HTMLElement | null>
  /** 气泡是否处于展示状态。 */
  visible: Ref<boolean>
  /** 气泡相对触发元素的垂直方向。 */
  placement: Ref<'top' | 'bottom'>
  /** 气泡固定定位与箭头偏移样式。 */
  tooltipStyle: Ref<Record<string, string>>
  /** 根据当前内容与触发元素位置打开气泡。 */
  open: (text: string) => Promise<void>
  /** 重新计算当前已打开气泡的位置。 */
  updatePosition: (text?: string) => void
  /** 立即关闭气泡并清理全局事件监听。 */
  close: () => void
}

/**
 * 提供挂载到 body 顶层的深色悬浮气泡定位与生命周期管理。
 *
 * @param prefix 气泡元素 ID 前缀
 * @returns 气泡状态与开关方法
 */
export function useFloatingTooltip(prefix = 'floating-tooltip'): FloatingTooltipHandle {
  /** 当前实例的气泡元素唯一 ID。 */
  const tooltipId = `${prefix}-${++tooltipSequence}`
  /** 触发元素 DOM 引用。 */
  const triggerRef = ref<HTMLElement | null>(null)
  /** 气泡元素 DOM 引用。 */
  const tooltipRef = ref<HTMLElement | null>(null)
  /** 当前是否展示气泡。 */
  const visible = ref(false)
  /** 当前展示方向（优先上方，空间不足时翻至下方）。 */
  const placement = ref<'top' | 'bottom'>('top')
  /** 当前气泡定位样式与箭头水平偏移变量。 */
  const tooltipStyle = ref<Record<string, string>>({
    top: '0px',
    left: '0px',
    '--tooltip-arrow-left': '50%',
  })
  /** 标记全局监听是否已绑定。 */
  let listenersBound = false
  /** 最近一次展示的气泡文本，用于尺寸估算回退。 */
  let latestText = ''

  /**
   * 计算气泡坐标、上下自动翻转与视口左右边缘钳制。
   *
   * @param text 可选的最新气泡文案
   */
  function updatePosition(text?: string): void {
    if (typeof text === 'string') {
      latestText = text
    }
    const trigger = triggerRef.value
    if (!trigger || !visible.value) return

    const rect = trigger.getBoundingClientRect()
    const viewportWidth = window.innerWidth || 1280
    const viewportHeight = window.innerHeight || 840
    const tipRect = tooltipRef.value?.getBoundingClientRect()
    /** 当 DOM 尚未产出测量宽高（如 jsdom 环境）时使用保守尺寸估算。 */
    const maxAllowedWidth = Math.max(80, Math.min(460, viewportWidth - EDGE_PADDING * 2))
    const tipWidth = tipRect && tipRect.width > 0
      ? tipRect.width
      : Math.min(maxAllowedWidth, Math.max(96, latestText.length * 7.5 + 20))
    const tipHeight = tipRect && tipRect.height > 0 ? tipRect.height : 32

    const anchorCenterX = rect.left + rect.width / 2
    const spaceAbove = rect.top - EDGE_PADDING
    const spaceBelow = viewportHeight - rect.bottom - EDGE_PADDING

    /** 默认位于触发元素正上方，上方空间不足且下方空间更宽裕时翻转至正下方。 */
    let nextPlacement: 'top' | 'bottom' = 'top'
    if (spaceAbove < tipHeight + TOOLTIP_GAP && spaceBelow > spaceAbove) {
      nextPlacement = 'bottom'
    }

    let top = nextPlacement === 'top'
      ? rect.top - tipHeight - TOOLTIP_GAP
      : rect.bottom + TOOLTIP_GAP
    const maxTop = Math.max(EDGE_PADDING, viewportHeight - tipHeight - EDGE_PADDING)
    top = Math.min(Math.max(EDGE_PADDING, top), maxTop)

    const maxLeft = Math.max(EDGE_PADDING, viewportWidth - tipWidth - EDGE_PADDING)
    const left = Math.min(Math.max(EDGE_PADDING, anchorCenterX - tipWidth / 2), maxLeft)
    const arrowLeft = Math.min(
      Math.max(ARROW_MARGIN, anchorCenterX - left),
      Math.max(ARROW_MARGIN, tipWidth - ARROW_MARGIN),
    )

    placement.value = nextPlacement
    tooltipStyle.value = {
      top: `${Math.round(top)}px`,
      left: `${Math.round(left)}px`,
      '--tooltip-arrow-left': `${Math.round(arrowLeft)}px`,
    }
  }

  /**
   * 按下 Escape 键时立即关闭当前气泡。
   *
   * @param event 全局键盘事件
   */
  function handleGlobalKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      close()
    }
  }

  /**
   * 注册全局滚动、缩放与 Esc 关闭监听。
   */
  function bindGlobalListeners(): void {
    if (listenersBound) return
    listenersBound = true
    window.addEventListener('scroll', close, { capture: true, passive: true })
    window.addEventListener('resize', close, { passive: true })
    window.addEventListener('keydown', handleGlobalKeydown)
  }

  /**
   * 注销全局监听，避免组件卸载或隐藏后残留。
   */
  function unbindGlobalListeners(): void {
    if (!listenersBound) return
    listenersBound = false
    window.removeEventListener('scroll', close, { capture: true })
    window.removeEventListener('resize', close)
    window.removeEventListener('keydown', handleGlobalKeydown)
  }

  /**
   * 打开气泡并在下一帧根据真实测量尺寸二次校准坐标。
   *
   * @param text 气泡展示的文本内容
   */
  async function open(text: string): Promise<void> {
    if (!text.trim()) {
      close()
      return
    }
    latestText = text
    visible.value = true
    bindGlobalListeners()
    updatePosition(text)
    await nextTick()
    if (visible.value) {
      updatePosition(text)
    }
  }

  /**
   * 立即关闭气泡并移除全局事件监听。
   */
  function close(): void {
    visible.value = false
    unbindGlobalListeners()
  }

  onBeforeUnmount(close)

  return {
    tooltipId,
    triggerRef,
    tooltipRef,
    visible,
    placement,
    tooltipStyle,
    open,
    updatePosition,
    close,
  }
}
