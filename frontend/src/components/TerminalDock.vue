<script setup>
import { computed, defineAsyncComponent, ref, toRef, watch } from 'vue'
import { useBodyScrollLock } from '@/composables/useBodyScrollLock'
import { useTerminalTabs } from '@/composables/useTerminalTabs'
import { getToken } from '@/utils/auth'
import { createTerminalTheme } from '@/utils/terminalTheme'
import { listTasks } from '@/api/task'
import { buildBlockingTaskMap } from '@/utils/deployTask'
import toast from '@/utils/toast'
import { isHostInEnvironment } from '@/utils/hostTerminal'
import TerminalHostPicker from './TerminalHostPicker.vue'

const TerminalPane = defineAsyncComponent(() => import('./TerminalDialog.vue'))
const props = defineProps({
  visible: Boolean,
  environmentId: [String, Number],
  environments: { type: Array, required: true },
  token: { type: String, default: '' },
  hosts: { type: Array, required: true },
  blockedServices: { type: Map, required: true }
})
const emit = defineEmits(['height', 'login-expired'])
const {
  tabs, active, expanded, open: openTab, close, select, setStatus, reconnect, findTab, closeBlocked
} = useTerminalTabs(toRef(props, 'environmentId'))
const defaultTheme = createTerminalTheme()
const environmentsById = computed(() => new Map(props.environments.map(({ id, name, color }) =>
  [String(id), { name, theme: createTerminalTheme(color) }]
)))
const environmentName = id => environmentsById.value.get(String(id))?.name || `环境 ${id}`
const themeFor = id => environmentsById.value.get(String(id))?.theme ?? defaultTheme
const dockTheme = computed(() => themeFor(active.value?.environmentId ?? props.environmentId))
const isCurrent = id => String(id) === String(props.environmentId)
const canSsh = computed(() => !!props.token && environmentsById.value.has(String(props.environmentId)))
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
watch(() => props.environmentId, () => { pickerAnchor.value = null })
watch(environmentsById, environments => {
  for (const tab of tabs.value) {
    if (!environments.has(String(tab.environmentId))) close(tab.id)
  }
})
watch(shown, visible => { if (!visible) pickerAnchor.value = null })
watch(() => active.value?.id, () => {
  if (!active.value) maximized.value = false
  const tab = tabList.value?.querySelector('.selected')
  tab?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
}, { flush: 'post' })

function canOpen({ host, serviceId, replica }, environmentId) {
  if (props.token !== getToken() || !environmentsById.value.has(String(environmentId))) return false
  if (host) return !!props.token && host.id && isHostInEnvironment(host, environmentId)
  if (isCurrent(environmentId) && props.blockedServices.has(String(serviceId))) return false
  return serviceId != null && replica?.id != null && replica.status === 'running' && !!replica.containerId
}

function open(target, independent = false) {
  if (!canOpen(target, props.environmentId)) return false
  pickerAnchor.value = null
  openTab(target, independent)
  focusRequest.value++
  return true
}

defineExpose({ open })

async function resume(tab, independent = false) {
  const { target, environmentId } = tab
  if (!canOpen(target, environmentId)) return

  // 任务面板只跟踪当前环境，跨环境重连容器时按原环境核对部署锁。
  if (!target.host && !isCurrent(environmentId)) {
    try {
      const tasks = await listTasks(environmentId)
      if (active.value?.id !== tab.id || !expanded.value || !shown.value || !canOpen(target, environmentId)) return
      if (buildBlockingTaskMap(tasks).has(String(target.serviceId))) {
        toast.warning('该服务正在部署，暂不可打开容器终端')
        return
      }
    } catch (error) {
      toast.error(`查询原环境部署任务失败：${error.message}`)
      return
    }
  }

  pickerAnchor.value = null
  if (independent) openTab(target, true, environmentId)
  else reconnect(tab.id)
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
  <section v-show="shown" class="terminal-dock" aria-label="终端工作区" :style="[dockTheme.style, { height }]">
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
          :style="themeFor(tab.environmentId).style" :class="{ selected: tab.id === active?.id }">
          <button type="button" class="tab-label" :aria-pressed="tab.id === active?.id"
            :title="`${environmentName(tab.environmentId)} / ${tab.title} · ${describe(tab)} · ${statusLabels[tab.status]}`"
            @click="select(tab.id); focusRequest++">
            <i class="dot" :class="tab.status"></i>
            <svg v-if="tab.target.host" viewBox="0 0 24 24" aria-label="SSH">
              <rect x="3" y="4" width="18" height="13" rx="2"/><path d="M8 21h8m-4-4v4M7 8l3 3-3 3m5 0h4"/>
            </svg>
            <svg v-else viewBox="0 0 24 24" aria-label="容器">
              <path d="m12 2 9 5v10l-9 5-9-5V7l9-5ZM3 7l9 5 9-5m-9 5v10"/>
            </svg>
            <span class="tab-caption">
              <span class="environment truncate">
                {{ environmentName(tab.environmentId) }}
              </span>
              <span class="truncate">{{ tab.title }}</span>
            </span>
            <small v-if="tab.number > 1">#{{ tab.number }}</small>
          </button>
          <button type="button" class="close-tab" :aria-label="`关闭 ${environmentName(tab.environmentId)} / ${tab.title} 会话 ${tab.number}`"
            title="关闭会话" @click="close(tab.id)">×</button>
        </div>
      </div>
      <button v-if="canSsh" ref="addButton" type="button" class="new-connection"
        :style="themeFor(environmentId).style" :title="`新建 SSH 连接 · ${environmentName(environmentId)}`"
        aria-label="新建 SSH 连接" @click="showPicker">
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
      :theme="themeFor(tab.environmentId).xterm" :style="themeFor(tab.environmentId).style"
      :focus-request="active?.id === tab.id ? focusRequest : 0"
      :host-token="token" :visible="shown && expanded && active?.id === tab.id"
      @status="setStatus(tab.id, $event)" @login-expired="emit('login-expired')" />
    <footer v-if="expanded && active" class="dock-footer">
      <span class="state" :class="active.status">{{ statusLabels[active.status] }}</span>
      <span class="truncate" :title="`${environmentName(active.environmentId)} / ${active.title} · ${describe(active)}`">
        <strong>{{ environmentName(active.environmentId) }}</strong>
        <small v-if="!isCurrent(active.environmentId)" class="cross-env">跨环境</small>
        / {{ active.title }} · {{ describe(active) }}
      </span>
      <small v-if="active.target.host" class="idle-hint">30 分钟无输入自动断开</small>
      <button v-if="active.status === 'closed'" type="button" class="retry" @click="resume(active)">重新连接</button>
      <button v-else type="button" title="为同一目标新建独立会话" @click="resume(active, true)">＋ 新会话</button>
    </footer>
    <TerminalHostPicker v-if="pickerAnchor !== null" :hosts="hosts" :environment-name="environmentName(environmentId)"
      :anchor="pickerAnchor" :find-tab="findTab" @open="open" @reconnect="resume"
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
  --terminal-border: color-mix(in srgb, var(--terminal-accent) 23%, var(--terminal-bg));
  color: #cbd5e1;
  background: var(--terminal-bg);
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
  background: color-mix(in srgb, var(--terminal-accent) 64%, var(--terminal-bg));
}
.resize-grip:hover::after, .resize-grip:active::after { background: var(--terminal-accent); width: 100%; }
.dock-bar, .dock-footer, .tab-list, .session-tab, button {
  display: flex;
  align-items: center;
}
.dock-bar {
  flex: 0 0 48px;
  background: color-mix(in srgb, var(--terminal-accent) 10%, var(--terminal-bg));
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
button:hover { color: white; background: var(--terminal-border); }
button:focus-visible { outline: 2px solid var(--terminal-accent); outline-offset: -3px; }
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
.brand svg, .new-connection { color: var(--terminal-accent); }
.brand svg { width: 21px; height: 21px; }
.tab-list {
  min-width: 0;
  height: 48px;
  overflow: auto hidden;
  overscroll-behavior-x: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--terminal-border) transparent;
}
.session-tab {
  height: 100%;
  flex: none;
  border-left: 1px solid var(--terminal-border);
  padding-right: 6px;
}
.selected {
  color: white;
  background: var(--terminal-bg);
  box-shadow: inset 0 3px color-mix(in srgb, var(--env-color) 70%, white);
}
.tab-label { padding-right: 8px; max-width: 295px; min-width: 0; }
.tab-caption {
  display: flex;
  align-items: center;
  min-width: 0;
  gap: 7px;
}
.environment {
  flex: none;
  max-width: min(45%, 104px);
  padding: 2px 6px;
  border-radius: 4px;
  color: var(--terminal-accent);
  background: color-mix(in srgb, var(--env-color) 23%, var(--terminal-bg));
  box-shadow: inset 3px 0 var(--env-color);
  font-size: 12px;
}
.tab-label:hover { background: color-mix(in srgb, var(--env-color) 12%, transparent); }
.tab-label small { color: var(--terminal-accent); }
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
.new-connection, .toggle { border-left: 1px solid var(--terminal-border); }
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
  border-top: 1px solid var(--terminal-border);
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
  border: 1px solid var(--terminal-border);
  color: var(--terminal-accent);
  border-radius: 6px;
}
.dock-footer strong { color: var(--terminal-accent); }
.cross-env { margin: 0 4px; font-size: 12px; }
.dock-footer .retry { color: var(--terminal-bg); background: var(--terminal-accent); border: none; }
.dock-footer .retry:hover { filter: brightness(1.1); }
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
  .tab-caption { flex-direction: column; align-items: flex-start; gap: 1px; }
  .tab-caption .truncate { max-width: 100%; }
  .environment { padding: 0 4px 0 6px; font-size: 11px; }
  .dock-footer { padding: 0 8px; gap: 8px; font-size: 12px; }
}
</style>
