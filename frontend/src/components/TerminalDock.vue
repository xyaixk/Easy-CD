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
import TerminalStats from './TerminalStats.vue'
import TerminalFiles from './TerminalFiles.vue'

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
  tabs, active, expanded, open: openTab, close, select, setStatus, updateTab, reconnect, findTab, closeBlocked
} = useTerminalTabs(toRef(props, 'environmentId'))
const defaultTheme = createTerminalTheme()
const environmentsById = computed(() => new Map(props.environments.map(({ id, name, color }) =>
  [String(id), { name, theme: createTerminalTheme(color) }]
)))
const environmentName = id => environmentsById.value.get(String(id))?.name || `环境 ${id}`
const themeFor = id => environmentsById.value.get(String(id))?.theme ?? defaultTheme
const isCurrent = id => String(id) === String(props.environmentId)
const canSsh = computed(() => !!props.token && environmentsById.value.has(String(props.environmentId)))
const hosts = computed(() => props.hosts.filter(host => host.id && isHostInEnvironment(host, props.environmentId)))
const shown = computed(() => props.visible && !!active.value)
const statusLabels = { connecting: '连接中', connected: '已连接', closed: '已断开' }

const tabList = ref(null)
const filePanels = ref([])
const fileTabs = computed(() => tabs.value.filter(tab => tab.fileSession && tab.status === 'connected'))

function dropFiles(tab, data) {
  const panel = filePanels.value.find(item => item.id === tab.id)
  if (panel) panel.drop(data, true)
  else toast.warning('文件通道尚未就绪，请确认后端版本并重新连接终端')
}
const pickerAnchor = ref(null)
const focusRequest = ref(0)
const maximized = ref(false)
const preferredHeight = ref('38dvh')
const height = computed(() => {
  if (!shown.value) return '0px'
  if (!expanded.value) return 'calc(48px + var(--terminal-gap))'
  if (maximized.value) return '100dvh'
  return `min(75dvh, max(200px, 100dvh - 340px), max(220px, ${preferredHeight.value}))`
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
watch(() => props.visible, visible => { if (!visible) pickerAnchor.value = null })
watch([tabList, () => active.value?.id, () => props.environmentId], ([list, id], _, onCleanup) => {
  if (id == null) {
    maximized.value = false
    return
  }
  const tab = list.querySelector('.selected')
  // 旋转屏幕、收起面板或切换环境时，保持当前会话可见。
  const observer = new ResizeObserver(() => tab.scrollIntoView({ block: 'nearest', inline: 'nearest' }))
  observer.observe(list)
  observer.observe(tab)
  onCleanup(() => observer.disconnect())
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

defineExpose({ open, showPicker })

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

function showPicker(button) {
  if (canSsh.value && props.visible) pickerAnchor.value = button.getBoundingClientRect()
}

function toggle() {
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
  <section v-show="shown" class="terminal-dock" :class="{ expanded: shown && expanded, maximized }"
    aria-label="终端工作区" @dragover.prevent @drop.prevent>
    <div v-if="expanded && !maximized" class="resize-grip" title="拖动调整终端高度"
      @pointerdown.prevent="$event.currentTarget.setPointerCapture($event.pointerId)"
      @pointermove="resize" @dblclick="preferredHeight = '38dvh'"></div>
    <div class="dock-bar">
      <button class="brand" type="button" aria-label="终端" :aria-expanded="expanded" @click="toggle">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m4 5 6 6-6 6m8 2h8"/></svg>
        <span>终端</span>
      </button>
      <div ref="tabList" class="tab-list" role="group" aria-label="终端会话" @wheel="scrollTabs">
        <div v-for="tab in tabs" :key="tab.id" class="session-tab"
          :style="themeFor(tab.environmentId).style" :class="{ selected: tab.id === active?.id }">
          <button type="button" class="tab-label" :aria-pressed="tab.id === active?.id"
            :title="`${environmentName(tab.environmentId)} / ${tab.title} · ${describe(tab)} · ${statusLabels[tab.status]}`"
            @click="select(tab.id); focusRequest++">
            <i class="dot" :class="tab.status" role="img" :aria-label="statusLabels[tab.status]"></i>
            <span class="tab-caption">
              <span class="environment truncate" :class="{ foreign: !isCurrent(tab.environmentId) }">
                {{ isCurrent(tab.environmentId) ? '' : '跨环境 · ' }}{{ environmentName(tab.environmentId) }}
              </span>
              <span class="truncate">{{ tab.title }}</span>
            </span>
            <small v-if="tab.number > 1">#{{ tab.number }}</small>
          </button>
          <button type="button" class="close-tab" :aria-label="`关闭 ${environmentName(tab.environmentId)} / ${tab.title} 会话 ${tab.number}`"
            title="关闭会话" @click="close(tab.id)">×</button>
        </div>
      </div>
      <button v-if="canSsh" type="button" class="new-connection"
        :title="`新建 SSH 连接 · ${environmentName(environmentId)}`"
        aria-label="新建 SSH 连接" aria-haspopup="dialog" @click="showPicker($event.currentTarget)">
        <svg viewBox="0 0 24 24"><path d="M5 12h14M12 5v14"/></svg>
        <span>新建连接</span>
      </button>
      <span class="spacer"></span>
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
      @files="updateTab(tab.id, { fileSession: $event })" @directory="updateTab(tab.id, { cwd: $event })"
      @drop-files="dropFiles(tab, $event)"
      @status="setStatus(tab.id, $event)" @login-expired="emit('login-expired')" />
    <footer v-if="active" v-show="shown && expanded" class="dock-footer">
      <span class="state" role="status"><i class="dot" :class="active.status"></i>{{ statusLabels[active.status] }}</span>
      <strong v-if="!isCurrent(active.environmentId)" class="foreign truncate">{{ environmentName(active.environmentId) }}</strong>
      <span class="address truncate" :title="`${environmentName(active.environmentId)} / ${active.title} · ${describe(active)}`">
        {{ describe(active) }}
      </span>
      <TerminalStats v-if="shown && expanded && active.status === 'connected'" :key="active.id"
        :tab="active" :environment-name="environmentName(active.environmentId)"
        :current="isCurrent(active.environmentId)" :hosts="hosts" />
      <TerminalFiles v-for="tab in fileTabs" :key="tab.fileSession" ref="filePanels"
        :tab="tab" :token="token" :environment-name="environmentName(tab.environmentId)"
        :visible="shown && expanded && active.id === tab.id" />
      <span class="spacer"></span>
      <small v-if="active.target.host && active.status === 'connected'" class="idle-hint">30 分钟无输入自动断开</small>
      <button v-if="active.status === 'closed'" type="button" class="retry" @click="resume(active)">重新连接</button>
      <button v-else type="button" title="为同一目标新建独立会话" @click="resume(active, true)">＋ 新会话</button>
    </footer>
  </section>
  <TerminalHostPicker v-if="pickerAnchor" :hosts="hosts" :environment-name="environmentName(environmentId)"
    :anchor="pickerAnchor" :find-tab="findTab" @open="open" @reconnect="resume"
    @close="pickerAnchor = null" />
</template>

<style scoped>
.terminal-dock {
  position: fixed;
  z-index: 120;
  inset: auto var(--workspace-gutter) var(--terminal-gap);
  max-width: calc(var(--content-max-width) - 2 * var(--workspace-gutter));
  margin-inline: auto;
  height: calc(var(--terminal-height) - var(--terminal-gap));
  display: flex;
  flex-direction: column;
  padding-inline: 14px;
  overscroll-behavior: contain;
  border-radius: 12px;
  background: var(--bg-secondary);
  box-shadow: 0 0 0 1px var(--border-color), 0 2px 12px #0f172a12;
  font-size: 14px;
}
/* 下缘留白遮住滚过的服务卡片，不让文字从面板下方露出。 */
.terminal-dock:not(.maximized)::after {
  content: '';
  position: absolute;
  inset: calc(100% + 1px) 0 auto;
  height: var(--terminal-gap);
  background: var(--bg-primary);
}
.terminal-dock.maximized {
  inset: 0;
  max-width: none;
  height: 100dvh;
  border-radius: 0;
  padding-inline: 12px;
}
.resize-grip {
  position: absolute;
  inset: 0 0 auto;
  height: 8px;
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
  background: var(--border-hover);
}
.resize-grip:hover::after, .resize-grip:active::after { background: var(--primary-color); width: 100%; }
.dock-bar, .dock-footer, .tab-list, .session-tab, .state, button {
  display: flex;
  align-items: center;
  gap: 8px;
}
.dock-bar {
  flex: 0 0 48px;
  white-space: nowrap;
  user-select: none;
}
.expanded .dock-bar { flex-basis: 50px; }
button {
  height: 34px;
  flex: none;
  background: transparent;
  color: var(--text-secondary);
  padding: 0 9px;
  border-radius: 7px;
  font-size: 13px;
  transition: background-color .15s, color .15s;
}
button:hover { color: var(--text-primary); background: var(--bg-hover); }
button:focus-visible { outline: 2px solid var(--primary-color); outline-offset: -2px; }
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
.brand { padding-left: 0; font-weight: 600; color: var(--text-primary); font-size: 14px; }
.brand svg {
  width: 28px;
  height: 28px;
  padding: 5px;
  color: var(--primary-color);
  background: var(--primary-light);
  border-radius: 8px;
}
.tab-list {
  min-width: 0;
  height: 100%;
  overflow: auto hidden;
  overscroll-behavior-x: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--border-hover) transparent;
}
.session-tab {
  gap: 0;
  flex: none;
  max-width: 320px;
  padding-right: 4px;
  border: 1px solid transparent;
  border-radius: 8px;
  --label-color: color-mix(in srgb, var(--env-color) 40%, var(--text-primary));
}
.session-tab:hover { background: var(--bg-hover); }
.session-tab.selected {
  border-color: color-mix(in srgb, var(--env-color) 60%, var(--border-color));
  background: color-mix(in srgb, var(--env-color) 11%, var(--bg-secondary));
}
.tab-label { flex: 1; min-width: 0; color: var(--text-primary); }
.tab-label:hover { background: transparent; }
.selected .tab-label { font-weight: 600; }
.tab-caption {
  display: flex;
  align-items: center;
  min-width: 0;
  gap: 9px;
}
.truncate {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.environment {
  flex: none;
  max-width: 128px;
  font-size: 12px;
  color: var(--label-color);
}
.foreign { color: #a64d08; font-weight: 600; }
.tab-label small { color: var(--label-color); }
.dot { width: 8px; height: 8px; flex: none; border-radius: 50%; }
.dot.connected { background: var(--success-color); }
.dot.connecting { background: var(--warning-color); }
.dot.closed { border: 1.5px solid var(--text-tertiary); }
.close-tab {
  width: 26px;
  height: 26px;
  justify-content: center;
  padding: 0;
  border-radius: 5px;
  font-size: 18px;
}
.close-tab:hover { color: var(--danger-color); background: var(--bg-secondary); }
.spacer { margin-left: auto; }
.new-connection, .dock-footer button {
  color: color-mix(in srgb, var(--primary-color) 75%, var(--text-primary));
  font-weight: 600;
}
.new-connection:hover, .dock-footer button:hover { background: var(--primary-light); }
.dock-footer {
  flex: 0 0 42px;
  gap: 16px;
  white-space: nowrap;
  color: var(--text-secondary);
  font-size: 13px;
}
.state { flex: none; font-weight: 600; }
.state:has(.connected) { color: #047857; }
.dock-footer strong { max-width: 30%; }
.dock-footer button { height: 30px; }
.dock-footer .retry { color: white; background: var(--primary-gradient); }
.idle-hint { font-size: 12px; }
.address { max-width: 30%; font-family: Consolas, monospace; }
@media (max-width: 1250px) {
  .idle-hint { display: none; }
}
@media (max-width: 900px) {
  .new-connection span { display: none; }
}
@media (max-width: 420px) {
  .dock-footer:has(.terminal-files) .address { display: none; }
  .dock-footer:has(.terminal-files) .state { margin-right: auto; }
}
@media (max-width: 640px) {
  .terminal-dock { padding-inline: 6px; }
  .dock-bar { gap: 3px; }
  .dock-bar > button { padding: 0 8px; }
  .dock-bar > .brand, .toggle span { display: none; }
  .session-tab { max-width: min(240px, 100vw - 178px); }
  .tab-label { padding: 0 6px 0 9px; gap: 6px; height: 38px; }
  .tab-caption { flex-direction: column; align-items: flex-start; gap: 0; }
  .tab-caption .truncate { max-width: 100%; }
  .environment { font-size: 11px; }
  .tab-list { scrollbar-width: none; }
  .dock-footer { gap: 8px; font-size: 12px; flex-basis: 38px; }
  .dock-footer button { font-size: 12px; padding: 0 6px; }
  .dock-footer .spacer { display: none; }
  .address { max-width: none; margin-right: auto; }
  .dock-footer strong + .address { display: none; }
  .dock-footer strong { margin-right: auto; }
}
@media (prefers-reduced-motion: reduce) {
  button { transition: none; }
}
</style>
