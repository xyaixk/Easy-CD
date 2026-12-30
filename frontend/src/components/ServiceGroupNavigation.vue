<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import ServiceGroupIcon from './ServiceGroupIcon.vue'
import { currentGroupKey, groupNavIcon } from '@/utils/groupNavigation'
import { getGroupCollapseKey } from '@/utils/serviceGroupCollapse'

const props = defineProps({
  board: { type: HTMLElement, required: true },
  toolbar: { type: HTMLElement, required: true },
  buckets: { type: Array, required: true }
})
const emit = defineEmits(['expand'])

const entries = computed(() => props.buckets.map(bucket => ({
  id: bucket.id,
  key: getGroupCollapseKey(bucket.id),
  icon: groupNavIcon(bucket.name, bucket.navIcon),
  label: `${bucket.name} · ${bucket.services.length} 个服务`
})))
const nav = ref(null)
const list = ref(null)
const open = ref(false)
const active = ref('')
const offset = ref(0)
const tooltip = ref(null)
let sections = []
let observer
let frame
let destination

const showTooltip = (event, entry) => {
  const rect = event.currentTarget.getBoundingClientRect()
  tooltip.value = { label: entry.label, top: rect.top - nav.value.getBoundingClientRect().top + rect.height / 2 }
}

const revealActive = () => {
  const item = list.value?.querySelector('[aria-current]')
  if (!item) return
  const top = item.offsetTop
  const bottom = top + item.offsetHeight
  if (top < list.value.scrollTop) list.value.scrollTop = top
  else if (bottom > list.value.scrollTop + list.value.clientHeight) {
    list.value.scrollTop = bottom - list.value.clientHeight
  }
}

watch([active, open], revealActive, { flush: 'post' })

function updateActive() {
  frame = null
  if (!props.board.getClientRects().length) return
  const atBottom = window.scrollY > 0 && window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 1
  // 最后几组可能无法滚到工具栏下沿，抵达页底时保留实际点击的目标。
  if (destination) {
    if ((atBottom || window.scrollY === 0) && Math.abs(window.scrollY - destination.top) < 2) {
      active.value = destination.key
      return
    }
    if (active.value === destination.key) destination = null
  }
  active.value = currentGroupKey(sections.map(section => ({
    key: section.dataset.groupId,
    top: section.getBoundingClientRect().top
  })), offset.value + 1, atBottom)
}

function scheduleUpdate() {
  if (frame == null) frame = requestAnimationFrame(updateActive)
}

function measureLayout() {
  // 搜索工具栏可能换行，跳转与吸顶导航共用实际高度。
  const style = getComputedStyle(props.toolbar)
  const stickyHeight = style.position === 'sticky' ? props.toolbar.offsetHeight : 0
  offset.value = parseFloat(style.top) + stickyHeight + 12
  tooltip.value = null
  scheduleUpdate()
}

function observeSections() {
  observer.disconnect()
  destination = null
  sections = [...props.board.querySelectorAll('.service-group')]
  observer.observe(props.toolbar)
  observer.observe(props.board)
  sections.forEach(section => observer.observe(section))
  measureLayout()
}

function scrollTo(top) {
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  window.scrollTo({ top, behavior: reducedMotion ? 'instant' : 'smooth' })
  open.value = false
  tooltip.value = null
  scheduleUpdate()
}

async function navigate(entry) {
  emit('expand', entry.id)
  await nextTick()
  const section = sections.find(item => item.dataset.groupId === entry.key)
  if (!section) return
  const target = window.scrollY + section.getBoundingClientRect().top - offset.value
  const limit = document.documentElement.scrollHeight - window.innerHeight
  destination = { key: entry.key, top: Math.max(0, Math.min(target, limit)) }
  scrollTo(destination.top)
}

function backToTop() {
  destination = null
  scrollTo(0)
}

function closeOutside(event) {
  if (!nav.value.contains(event.target)) open.value = false
}

watch(() => entries.value.map(entry => entry.key).join(','), observeSections, { flush: 'post' })
onMounted(() => {
  observer = new ResizeObserver(measureLayout)
  observeSections()
  window.addEventListener('scroll', scheduleUpdate, { passive: true })
  window.addEventListener('resize', measureLayout)
  document.addEventListener('pointerdown', closeOutside)
})
onUnmounted(() => {
  observer.disconnect()
  cancelAnimationFrame(frame)
  window.removeEventListener('scroll', scheduleUpdate)
  window.removeEventListener('resize', measureLayout)
  document.removeEventListener('pointerdown', closeOutside)
})
</script>

<template>
  <nav ref="nav" class="group-navigation" :class="{ open }" aria-label="分组导航"
    :style="{ '--nav-top': offset + 'px' }" @keydown.esc="open = false; tooltip = null">
    <div ref="list" class="nav-list" @scroll="tooltip = null">
      <button v-for="entry in entries" :key="entry.key" type="button"
        :aria-label="entry.label" :aria-current="active === entry.key ? 'location' : undefined"
        @mouseenter="showTooltip($event, entry)" @mouseleave="tooltip = null"
        @focus="showTooltip($event, entry)" @blur="tooltip = null" @click="navigate(entry)">
        <ServiceGroupIcon :text="entry.icon" />
      </button>
    </div>
    <div class="nav-footer">
      <button type="button" aria-label="回到顶部" title="回到顶部" @click="backToTop">
        <svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
          <path d="M4 4h16M5 15l7-7 7 7M12 8v13" />
        </svg>
      </button>
    </div>
    <button class="nav-toggle" type="button" aria-label="分组导航" :aria-expanded="open" @click="open = !open">
      <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
        <path :d="open ? 'M6 6l12 12M6 18L18 6' : 'M3 6h3m3 0h12M3 12h3m3 0h12M3 18h3m3 0h12'" />
      </svg>
    </button>
    <span v-if="tooltip" class="nav-tip" aria-hidden="true" :style="{ top: tooltip.top + 'px' }">
      {{ tooltip.label }}
    </span>
  </nav>
</template>

<style scoped>
.group-navigation {
  position: sticky;
  top: var(--nav-top);
  align-self: start;
  grid-column: 2;
  grid-row: 1 / span 2;
  z-index: 20;
  display: flex;
  flex-direction: column;
  width: 52px;
  /* 在工具栏吸顶前也给底部按钮留出空间。 */
  max-height: max(64px, 100dvh - var(--nav-top) - 3.5rem - var(--terminal-height, 0px));
  background: var(--bg-secondary);
  border: 1px solid var(--border-color);
  border-radius: 12px;
  box-shadow: var(--shadow-sm);
}
.nav-list {
  position: relative;
  padding: 7px;
  scroll-padding-block: 7px;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: none;
}
button {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  font-size: 1rem;
  font-weight: 600;
  color: var(--text-secondary);
  cursor: pointer;
}
.nav-list button + button { margin-top: 8px; }
button:hover, button:focus-visible {
  background: var(--primary-light);
  color: var(--primary-color);
}
button[aria-current], .nav-toggle {
  background: var(--primary-color);
  color: white;
}
button:focus-visible {
  outline: 2px solid var(--primary-color);
  outline-offset: 2px;
}
.nav-footer {
  margin: 0 7px;
  padding: 6px 0;
  border-top: 1px solid var(--border-color);
}
.nav-tip {
  position: absolute;
  right: calc(100% + 10px);
  transform: translateY(-50%);
  padding: 7px 12px;
  width: max-content;
  max-width: min(240px, 65vw);
  overflow-wrap: anywhere;
  border-radius: 7px;
  color: white;
  background: #293346;
  font-size: 0.85rem;
  pointer-events: none;
}
.nav-tip::after {
  content: '';
  position: absolute;
  top: calc(50% - 5px);
  left: 100%;
  border: 5px solid transparent;
  border-left-color: #293346;
}
.nav-toggle { display: none; }
@media (max-width: 1150px) {
  .group-navigation {
    position: fixed;
    inset: auto calc(12px + var(--locked-scrollbar-width, 0px)) calc(16px + var(--terminal-height, 0px)) auto;
    box-shadow: var(--shadow-md);
    max-height: clamp(104px, 100dvh - var(--terminal-height, 0px) - 100px, 70dvh);
  }
  .nav-toggle { display: grid; margin: 7px; flex-shrink: 0; }
  .group-navigation:not(.open) :is(.nav-list, .nav-footer, .nav-tip) { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  button { transition: none; }
}
</style>
