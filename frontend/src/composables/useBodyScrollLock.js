import { onScopeDispose, toValue, watch } from 'vue'

const activeLocks = new Set()
let savedStyles = null

function lockPage(token) {
  if (activeLocks.has(token)) return
  activeLocks.add(token)
  if (activeLocks.size > 1 || typeof document === 'undefined') return

  const root = document.documentElement
  const body = document.body
  const scrollbarWidth = Math.max(window.innerWidth - root.getBoundingClientRect().width, 0)
  const bodyPaddingRight = Number.parseFloat(window.getComputedStyle(body).paddingRight) || 0

  savedStyles = {
    rootOverflow: root.style.overflow,
    rootOverscrollBehavior: root.style.overscrollBehavior,
    rootScrollbarGutter: root.style.scrollbarGutter,
    scrollbarOffset: body.style.getPropertyValue('--locked-scrollbar-width'),
    bodyPaddingRight: body.style.paddingRight
  }

  // 只锁定根滚动容器，避免 body 成为吸顶元素的新滚动祖先。
  root.style.overflow = 'hidden'
  root.style.overscrollBehavior = 'none'
  // 将滚动条预留宽度转给页面内容，固定定位的遮罩仍可覆盖整个视口。
  root.style.scrollbarGutter = 'auto'
  if (scrollbarWidth > 0) {
    body.style.setProperty('--locked-scrollbar-width', `${scrollbarWidth}px`)
    body.style.paddingRight = `${bodyPaddingRight + scrollbarWidth}px`
  }
}

function unlockPage(token) {
  if (!activeLocks.delete(token) || activeLocks.size > 0 || !savedStyles || typeof document === 'undefined') {
    return
  }

  const root = document.documentElement
  const body = document.body
  root.style.overflow = savedStyles.rootOverflow
  root.style.overscrollBehavior = savedStyles.rootOverscrollBehavior
  root.style.scrollbarGutter = savedStyles.rootScrollbarGutter
  body.style.setProperty('--locked-scrollbar-width', savedStyles.scrollbarOffset)
  body.style.paddingRight = savedStyles.bodyPaddingRight
  savedStyles = null
}

export function useBodyScrollLock(locked) {
  const token = Symbol('body-scroll-lock')

  watch(
    () => Boolean(toValue(locked)),
    shouldLock => {
      if (shouldLock) lockPage(token)
      else unlockPage(token)
    },
    { immediate: true, flush: 'sync' }
  )

  onScopeDispose(() => unlockPage(token))
}
