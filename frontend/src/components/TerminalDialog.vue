<script setup>
import { computed, ref, watch, onBeforeUnmount, nextTick } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { getToken } from '@/utils/auth'
import { useBodyScrollLock } from '@/composables/useBodyScrollLock'
import { sendHostInput } from '@/utils/hostTerminal'

const props = defineProps({
  visible: { type: Boolean, default: false },
  host: { type: Object, default: null },
  hostToken: { type: String, default: '' },
  serviceId: { type: [Number, String], default: null },
  replica: { type: Object, default: () => ({}) }
})

useBodyScrollLock(() => props.visible)

const emit = defineEmits(['update:visible', 'login-expired'])

// 连接状态：connecting / connected / closed
const connStatus = ref('connecting')
const expanded = ref(false)
const title = computed(() => props.host
  ? 'SSH · ' + (props.host.hostname || props.host.ip)
  : props.replica.name || '容器终端')

const termRef = ref(null)
let term = null
let fitAddon = null
let ws = null
let resizeObserver = null

const statusText = {
  connecting: '连接中',
  connected: '已连接',
  closed: '已断开'
}

const buildWsUrl = () => {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
  if (props.host) return proto + '//' + location.host + '/api/terminal/host'
  const params = new URLSearchParams({
    serviceId: String(props.serviceId),
    replicaId: String(props.replica.id || '')
  })
  const token = getToken()
  if (token) params.set('token', token)
  return `${proto}//${location.host}/api/terminal?${params.toString()}`
}

const sendResize = () => {
  if (connStatus.value === 'connected' && ws?.readyState === WebSocket.OPEN && term) {
    ws.send('1' + JSON.stringify({ cols: term.cols, rows: term.rows }))
  }
}

const initTerminal = () => {
  term = new Terminal({
    cursorBlink: true,
    fontSize: 13,
    fontFamily: "'Courier New', Consolas, monospace",
    scrollback: 5000,
    theme: {
      background: '#0f172a',
      foreground: '#e2e8f0',
      cursor: '#e2e8f0',
      selectionBackground: 'rgba(148, 163, 184, 0.3)'
    }
  })
  fitAddon = new FitAddon()
  term.loadAddon(fitAddon)
  term.open(termRef.value)
  fitAddon.fit()
  term.focus()

  // 键盘输入 -> 后端（'0' 前缀）
  term.onData((data) => {
    if (connStatus.value === 'connected' && ws?.readyState === WebSocket.OPEN) {
      if (props.host) sendHostInput(ws, data)
      else ws.send('0' + data)
    }
  })

  // 容器尺寸变化自适应并同步 PTY 大小
  resizeObserver = new ResizeObserver(() => {
    if (!fitAddon) return
    try { fitAddon.fit() } catch (_) { return }
    sendResize()
  })
  resizeObserver.observe(termRef.value)
}

const connect = () => {
  connStatus.value = 'connecting'
  term.reset()
  term.focus()
  term.writeln('\x1b[90m正在连接 ' + title.value + ' ...\x1b[0m')

  ws = new WebSocket(buildWsUrl())
  ws.binaryType = 'arraybuffer'

  const ready = () => {
    connStatus.value = 'connected'
    sendResize()
  }
  ws.onopen = () => {
    if (!props.host) return ready()
    // 握手期间若其他标签页切换了账号，不能用新账号打开旧终端。
    if (!props.hostToken || props.hostToken !== getToken()) return ws.close()
    ws.send(JSON.stringify({ hostId: props.host.id, token: props.hostToken }))
  }
  ws.onmessage = (event) => {
    if (!term) return
    if (props.host && event.data === 'ready') return ready()
    if (typeof event.data === 'string') {
      term.write(event.data)
    } else {
      term.write(new Uint8Array(event.data))
    }
  }
  ws.onclose = (event) => {
    connStatus.value = 'closed'
    ws = null
    if (props.host && event.code === 1008) {
      emit('login-expired')
      return
    }
    const reason = props.host && event.reason ? event.reason : '连接已断开'
    term?.writeln('\r\n\x1b[90m[' + reason + ']\x1b[0m')
  }
}

const teardown = () => {
  expanded.value = false
  if (resizeObserver) { resizeObserver.disconnect(); resizeObserver = null }
  if (ws) {
    ws.onopen = ws.onmessage = ws.onclose = null
    ws.close()
    ws = null
  }
  if (term) { term.dispose(); term = null }
  fitAddon = null
}

watch(() => props.visible, async (val) => {
  if (val) {
    await nextTick()
    if (!props.visible || !termRef.value || term) return
    initTerminal()
    connect()
  } else {
    teardown()
  }
}, { immediate: true })

const handleClose = () => {
  emit('update:visible', false)
}

onBeforeUnmount(teardown)
</script>

<template>
  <Teleport to="body">
    <Transition name="dialog-fade">
      <div v-if="visible" class="dialog-overlay" :class="{ expanded }">
        <div class="dialog-container" @click.stop>
          <div class="dialog-header">
            <div class="header-content">
              <div class="header-icon">
                <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <polyline points="4 17 10 11 4 5"/>
                  <line x1="12" y1="19" x2="20" y2="19"/>
                </svg>
              </div>
              <h3 :title="title">{{ title }}</h3>
              <span class="conn-status" :class="connStatus">{{ statusText[connStatus] }}</span>
            </div>
            <button
              type="button" class="btn-close btn-expand" :aria-label="expanded ? '退出全屏' : '全屏'"
              :title="expanded ? '退出全屏' : '全屏'" @click="expanded = !expanded; term?.focus()"
            >
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                <path v-if="expanded" d="M3 9h6V3m6 0v6h6M3 15h6v6m6 0v-6h6"/>
                <path v-else d="M3 9V3h6m6 0h6v6M3 15v6h6m6 0h6v-6"/>
              </svg>
            </button>
            <button class="btn-close" aria-label="关闭终端" @click="handleClose">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <line x1="18" y1="6" x2="6" y2="18"/>
                <line x1="6" y1="6" x2="18" y2="18"/>
              </svg>
            </button>
          </div>

          <div class="terminal-body">
            <div ref="termRef" class="terminal-container"></div>
          </div>

          <div class="dialog-footer">
            <span v-if="host" class="footer-hint">宿主机 {{ host.ip }} · 30 分钟无输入自动断开</span>
            <span v-else class="footer-hint">连接节点 {{ replica.nodeIp || replica.node || '-' }} · 容器 {{ replica.containerId || '-' }}</span>
            <button v-if="connStatus === 'closed'" type="button" class="btn btn-secondary" @click="connect">重新连接</button>
            <button class="btn btn-secondary" @click="handleClose">关闭</button>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.dialog-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.5);
  backdrop-filter: blur(4px);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 10001;
  padding: 1rem;
}

.dialog-container {
  background: var(--bg-secondary);
  border-radius: 16px;
  width: 100%;
  max-width: 960px;
  height: 640px;
  max-height: 90vh;
  display: flex;
  flex-direction: column;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.3);
  overflow: hidden;
}

.dialog-overlay.expanded { padding: 0; }
.expanded .dialog-container {
  max-width: none;
  max-height: none;
  height: 100%;
  border-radius: 0;
}

.dialog-header {
  padding: 0.875rem 1.5rem;
  background: var(--primary-gradient);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}

.header-content {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 1rem;
}

.header-icon {
  flex-shrink: 0;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.2);
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
}

.dialog-header h3 {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  margin: 0;
  font-size: 1.15rem;
  font-weight: 600;
  color: white;
  font-family: 'Courier New', monospace;
}

.conn-status {
  flex-shrink: 0;
  padding: 0.25rem 0.625rem;
  border-radius: 999px;
  font-size: 0.75rem;
  font-weight: 500;
  background: rgba(255, 255, 255, 0.2);
  color: white;
}

.conn-status.connected {
  background: rgba(34, 197, 94, 0.35);
}

.conn-status.closed {
  background: rgba(239, 68, 68, 0.4);
}

.btn-close {
  flex-shrink: 0;
  width: 36px;
  height: 36px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.2);
  border: none;
  color: white;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.2s;
}

.btn-expand {
  margin: 0 0.5rem 0 auto;
}

.btn-close:hover {
  background: rgba(255, 255, 255, 0.3);
  transform: scale(1.1);
}

/* 终端区域：深色底、内边距和 xterm 背景一致 */
.terminal-body {
  flex: 1;
  min-height: 0;
  background: #0f172a;
  padding: 0.75rem;
}

.terminal-container {
  width: 100%;
  height: 100%;
}

/* xterm 自身滚动条深色化 */
.terminal-container :deep(.xterm-viewport) {
  overscroll-behavior: contain;
}

.terminal-container :deep(.xterm-viewport)::-webkit-scrollbar {
  width: 8px;
}

.terminal-container :deep(.xterm-viewport)::-webkit-scrollbar-track {
  background: #0f172a;
}

.terminal-container :deep(.xterm-viewport)::-webkit-scrollbar-thumb {
  background: #334155;
  border-radius: 4px;
}

.dialog-footer {
  gap: 0.65rem;
  padding: 1rem 2rem;
  border-top: 1px solid var(--border-color);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
  background: var(--bg-secondary);
}

.footer-hint {
  margin-right: auto;
  overflow-wrap: anywhere;
  font-size: 0.78rem;
  color: var(--text-tertiary);
  font-family: 'Courier New', monospace;
}

.btn {
  flex-shrink: 0;
  padding: 0.625rem 1.5rem;
  border-radius: 8px;
  font-weight: 500;
  font-size: 0.9rem;
  transition: all 0.2s;
  cursor: pointer;
  border: none;
}

.btn-secondary {
  background: white;
  border: 2px solid var(--border-color);
  color: var(--text-primary);
}

.btn-secondary:hover {
  border-color: var(--border-hover);
  background: var(--bg-hover);
}

@media (max-width: 600px) {
  .dialog-header, .dialog-footer { padding: 0.65rem; }
  .header-content { gap: 0.35rem; }
  .header-icon { display: none; }
  .dialog-header h3 { font-size: 0.9rem; }
  .conn-status { margin-right: 0.35rem; padding: 0.2rem 0.35rem; }
  .btn { padding: 0.4rem 0.55rem; font-size: 0.8rem; }
}

.dialog-fade-enter-active,
.dialog-fade-leave-active {
  transition: opacity 0.3s;
}

.dialog-fade-enter-active .dialog-container,
.dialog-fade-leave-active .dialog-container {
  transition: transform 0.3s, opacity 0.3s;
}

.dialog-fade-enter-from,
.dialog-fade-leave-to {
  opacity: 0;
}

.dialog-fade-enter-from .dialog-container,
.dialog-fade-leave-to .dialog-container {
  transform: scale(0.9);
  opacity: 0;
}
</style>
