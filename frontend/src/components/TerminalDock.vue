<script setup>
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { useBodyScrollLock } from '@/composables/useBodyScrollLock'
import { useTerminalTabs } from '@/composables/useTerminalTabs'
import { getToken } from '@/utils/auth'
import { isHostInEnvironment } from '@/utils/hostTerminal'
import TerminalHostPicker from './TerminalHostPicker.vue'

const TerminalPane = defineAsyncComponent(() => import('./TerminalDialog.vue'))
const props = defineProps({
  visible: Boolean,
  environmentId: [String, Number],
  environmentName: String,
  token: { type: String, default: '' },
  hosts: { type: Array, required: true },
  blockedServices: { type: Map, required: true }
})
const emit = defineEmits(['height', 'login-expired'])
const {
  tabs, active, expanded, open: openTab, close, select, setStatus, reconnect, findTab, closeBlocked
} = useTerminalTabs()
const canSsh = computed(() => !!props.token && props.environmentId != null)
const hosts = computed(() => props.hosts.filter(host => host.id && isHostInEnvironment(host, props.environmentId)))
const shown = computed(() => props.visible && (canSsh.value || !!active.value))
const statusLabels = { connecting: '连接中', connected: '已连接', closed: '已断开' }
const counts = computed(() => Object.entries(statusLabels)
  .map(([status, text]) => ({ text, count: tabs.value.filter(tab => tab.status === status).length }))
  .filter(item => item.count)
  .map(item => `${item.count} ${item.text}`).join('  /  '))

const tabList = ref(null)
const addButton = ref(null)
const pickerAnchor = ref(null)
const focusRequest = ref(0)
const maximized = ref(false)
const preferredHeight = ref('38dvh')
const height = computed(() => {
  if (!shown.value) return '0px'
  if (!expanded.value) return '48px'
  if (maximized.value) return '100dvh'
  return `min(80dvh, max(220px, ${preferredHeight.value}))`
})

useBodyScrollLock(() => shown.value && maximized.value && expanded.value)
watch(height, value => emit('height', value), { immediate: true })
watch(() => props.blockedServices, closeBlocked)
watch(shown, visible => { if (!visible) pickerAnchor.value = null })
watch(() => active.value?.id, () => {
  if (!active.value) maximized.value = false
  const tab = tabList.value?.querySelector('.selected')
  tab?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
}, { flush: 'post' })

function canOpen({ host, serviceId, replica }) {
  if (props.token !== getToken() || props.environmentId == null) return false
  if (host) return canSsh.value && host.id && isHostInEnvironment(host, props.environmentId)
  return serviceId != null && !props.blockedServices.has(String(serviceId))
    && replica?.id != null && replica.status === 'running' && !!replica.containerId
}

function open(target, independent = false) {
  if (!canOpen(target)) return false
  pickerAnchor.value = null
  openTab(target, independent)
  focusRequest.value++
  return true
}

defineExpose({ open })

function retry(tab) {
  if (!canOpen(tab.target)) return
  pickerAnchor.value = null
  reconnect(tab.id)
}

function showPicker() {
  if (canSsh.value) pickerAnchor.value = addButton.value.getBoundingClientRect().left
}

function toggle() {
  if (!active.value) return showPicker()
  maximized.value = false
  expanded.value = !expanded.value
}

function resize(event) {
  if (!event.currentTarget.hasPointerCapture(event.pointerId)) return
  preferredHeight.value = window.innerHeight - event.clientY + 'px'
}

function scrollTabs(event) {
  const list = tabList.value
  if (list.scrollWidth <= list.clientWidth || event.deltaX || !event.deltaY) return
  event.preventDefault()
  list.scrollLeft += event.deltaY
}

function describe(tab) {
  const { host, replica } = tab.target
  return host ? `SSH · ${host.ip}` : `容器 · ${replica.nodeIp || replica.node || '-'} · ${replica.containerId}`
}
</script>

<template>
  <section v-show="shown" class="terminal-dock" aria-label="终端工作区" :style="{ height }">
    <div v-if="expanded && !maximized" class="resize-grip" title="拖动调整终端高度"
      @pointerdown.prevent="$event.currentTarget.setPointerCapture($event.pointerId)"
      @pointermove="resize" @dblclick="preferredHeight = '38dvh'"></div>
    <div class="dock-bar">
      <button class="brand" type="button" aria-label="终端" :aria-expanded="expanded" @click="toggle">
        <svg viewBox="0 0 24 24"><path d="m4 5 6 6-6 6m8 2h8"/></svg>
        <span>终端</span>
      </button>
      <div ref="tabList" class="tab-list" role="group" aria-label="终端会话" @wheel="scrollTabs">
        <div v-for="tab in tabs" :key="tab.id" class="session-tab"
          :class="{ selected: tab.id === active?.id }">
          <button type="button" class="tab-label" :aria-pressed="tab.id === active?.id"
            :title="`${tab.title} · ${describe(tab)} · ${statusLabels[tab.status]}`"
            @click="select(tab.id); focusRequest++">
            <i class="dot" :class="tab.status"></i>
            <svg v-if="tab.target.host" viewBox="0 0 24 24" aria-label="SSH">
              <rect x="3" y="4" width="18" height="13" rx="2"/><path d="M8 21h8m-4-4v4M7 8l3 3-3 3m5 0h4"/>
            </svg>
            <svg v-else viewBox="0 0 24 24" aria-label="容器">
              <path d="m12 2 9 5v10l-9 5-9-5V7l9-5ZM3 7l9 5 9-5m-9 5v10"/>
            </svg>
            <span class="truncate">{{ tab.title }}</span>
            <small v-if="tab.number > 1">#{{ tab.number }}</small>
          </button>
          <button type="button" class="close-tab" :aria-label="`关闭 ${tab.title} 会话 ${tab.number}`"
            title="关闭会话" @click="close(tab.id)">×</button>
        </div>
      </div>
      <button v-if="canSsh" ref="addButton" type="button" class="new-connection"
        title="新建 SSH 连接" aria-label="新建 SSH 连接" @click="showPicker">
        <svg viewBox="0 0 24 24"><path d="M5 12h14M12 5v14"/></svg>
        <span>新建连接</span>
      </button>
      <span class="summary" aria-live="polite">{{ counts }}</span>
      <button v-if="expanded" type="button" class="maximize" :aria-label="maximized ? '还原' : '全屏'"
        :title="maximized ? '还原' : '全屏'" @click="maximized = !maximized; focusRequest++">
        <svg viewBox="0 0 24 24">
          <path v-if="maximized" d="M3 9h6V3m6 0v6h6M3 15h6v6m6 0v-6h6"/>
          <path v-else d="M3 9V3h6m6 0h6v6M3 15v6h6m6 0h6v-6"/>
        </svg>
      </button>
      <button type="button" class="toggle" :aria-expanded="expanded" :aria-label="expanded ? '收起终端' : '展开终端'" @click="toggle">
        <svg viewBox="0 0 24 24"><path :d="expanded ? 'm6 9 6 6 6-6' : 'm6 15 6-6 6 6'"/></svg>
        <span>{{ expanded ? '收起' : '展开' }}</span>
      </button>
    </div>
    <TerminalPane v-for="tab in tabs" :key="`${tab.id}:${tab.revision}`" v-bind="tab.target"
      :focus-request="active?.id === tab.id ? focusRequest : 0"
      :host-token="token" :visible="shown && expanded && active?.id === tab.id"
      @status="setStatus(tab.id, $event)" @login-expired="emit('login-expired')" />
    <footer v-if="expanded && active" class="dock-footer">
      <span class="state" :class="active.status">{{ statusLabels[active.status] }}</span>
      <span class="truncate" :title="describe(active)">
        {{ environmentName }} / {{ active.title }} · {{ describe(active) }}
      </span>
      <small v-if="active.target.host" class="idle-hint">30 分钟无输入自动断开</small>
      <button v-if="active.status === 'closed'" type="button" class="retry" @click="retry(active)">重新连接</button>
      <button v-else type="button" title="为同一目标新建独立会话" @click="open(active.target, true)">＋ 新会话</button>
    </footer>
    <TerminalHostPicker v-if="pickerAnchor !== null" :hosts="hosts" :environment-name="environmentName"
      :anchor="pickerAnchor" :find-tab="findTab" @open="open" @reconnect="retry"
      @close="pickerAnchor = null" />
  </section>
</template>

<style scoped>
.terminal-dock {
  position: fixed;
  z-index: 120;
  inset: auto 0 0;
  /* xterm 使用虚拟滚动；由整个面板拦住到达边界后传给页面的滚动。 */
  overflow: hidden;
  overscroll-behavior: contain;
  display: flex;
  flex-direction: column;
  color: #cbd5e1;
  background: #0f172a;
  box-shadow: 0 -2px 12px #0f172a19;
  font-size: 14px;
}
.resize-grip {
  position: absolute;
  inset: 0 0 auto;
  height: 8px;
  z-index: 1;
  cursor: ns-resize;
  touch-action: none;
}
.resize-grip::after {
  content: '';
  display: block;
  margin: 0 auto;
  width: 56px;
  height: 3px;
  border-radius: 3px;
  background: #8494ad;
}
.resize-grip:hover::after, .resize-grip:active::after { background: #a5b4fc; width: 100%; }
.dock-bar, .dock-footer, .tab-list, .session-tab, button {
  display: flex;
  align-items: center;
}
.dock-bar {
  flex: 0 0 48px;
  background: #1e293b;
  white-space: nowrap;
  user-select: none;
}
button {
  height: 100%;
  flex: none;
  gap: 7px;
  background: transparent;
  color: inherit;
  padding: 0 13px;
  font-size: 14px;
}
button:hover { color: white; background: #334155; }
button:focus-visible { outline: 2px solid #a5b4fc; outline-offset: -3px; }
svg {
  flex: none;
  width: 17px;
  height: 17px;
  stroke: currentColor;
  stroke-width: 1.8;
  fill: none;
  stroke-linejoin: round;
  stroke-linecap: round;
}
.brand { padding: 0 20px; font-weight: 600; color: white; }
.brand svg, .new-connection { color: #c7d2fe; }
.brand svg { width: 21px; height: 21px; }
.tab-list {
  min-width: 0;
  height: 48px;
  overflow: auto hidden;
  overscroll-behavior-x: contain;
  scrollbar-width: thin;
  scrollbar-color: #64748b transparent;
}
.session-tab {
  height: 100%;
  flex: none;
  border-left: 1px solid #334155;
  padding-right: 6px;
}
.selected {
  color: white;
  background: #0f172a;
  box-shadow: inset 0 3px #91a3ff;
}
.tab-label { padding-right: 8px; max-width: 245px; min-width: 0; }
.tab-label:hover { background: #64748b26; }
.tab-label small { color: #c7d2fe; }
.dot { width: 8px; height: 8px; flex: none; border-radius: 50%; }
.connected { color: #34d399; }
.connecting { color: #fbbf24; }
.closed { color: #a7b5ca; }
.dot.closed { border: 1.5px solid currentColor; }
.dot:not(.closed) { background: currentColor; }
.close-tab {
  width: 26px;
  height: 26px;
  justify-content: center;
  padding: 0;
  border-radius: 4px;
  font-size: 18px;
}
.new-connection, .toggle { border-left: 1px solid #334155; }
.summary {
  margin-left: auto;
  padding: 0 16px;
  font-size: 12px;
  color: #b5c3d9;
}
.dock-footer {
  flex: 0 0 42px;
  gap: 16px;
  padding: 0 16px;
  white-space: nowrap;
  border-top: 1px solid #334155;
  font-size: 13px;
}
.truncate {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.dock-footer .truncate { margin-right: auto; }
.dock-footer button {
  padding: 0 10px;
  height: 29px;
  font-size: 13px;
  border: 1px solid #475569;
  border-radius: 6px;
}
.dock-footer .retry { color: white; background: #5168d5; border: none; }
.dock-footer .retry:hover { background: #667eea; }
.idle-hint { color: #a7b5ca; font-size: 12px; }
@media (max-width: 900px) {
  .summary { font-size: 0; padding: 0; }
  .idle-hint { display: none; }
}
@media (max-width: 600px) {
  .dock-bar > button { padding: 0 10px; }
  .dock-bar:has(.session-tab) > button span { display: none; }
  .dock-bar:not(:has(.session-tab)) > .brand span { display: none; }
  .tab-label { padding: 0 6px 0 9px; max-width: min(160px, 100vw - 200px); gap: 5px; }
  .dock-footer { padding: 0 8px; gap: 8px; font-size: 12px; }
}
</style>
