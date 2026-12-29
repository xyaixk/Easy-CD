<script setup>
import { computed, ref, watch, nextTick, onMounted, onBeforeUnmount } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { getToken } from '@/utils/auth'
import { attachTerminalShortcuts } from '@/utils/consoleShortcuts'
import { sendHostInput } from '@/utils/hostTerminal'
import { oscDirectory } from '@/utils/terminalFiles'

const props = defineProps({
  visible: { type: Boolean, default: false },
  focusRequest: Number,
  theme: { type: Object, required: true },
  host: { type: Object, default: null },
  hostToken: { type: String, default: '' },
  serviceId: { type: [Number, String], default: null },
  replica: { type: Object, default: () => ({}) }
})

const emit = defineEmits(['status', 'login-expired', 'files', 'directory', 'drop-files'])
const dragging = ref(false)
function dragOver(event) {
  if (event.dataTransfer.types.includes('Files')) dragging.value = true
}
function drop(event) {
  dragging.value = false
  if (event.dataTransfer.types.includes('Files')) emit('drop-files', event.dataTransfer)
}

const connStatus = ref('connecting')
watch(connStatus, status => emit('status', status))
const title = computed(() => props.host
  ? 'SSH · ' + (props.host.hostname || props.host.ip)
  : props.replica.name || '容器终端')

const termRef = ref(null)
let term = null
let fitAddon = null
let ws = null
let resizeObserver = null

const fit = () => {
  if (!props.visible || !termRef.value?.clientWidth || !termRef.value.clientHeight) return
  fitAddon.fit()
  sendResize()
}

const buildWsUrl = () => {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
  if (props.host) return proto + '//' + location.host + '/api/terminal/host'
  const params = new URLSearchParams({
    files: '1',
    serviceId: String(props.serviceId),
    replicaId: String(props.replica.id || '')
  })
  const token = props.hostToken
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
    fontFamily: "Consolas, 'Courier New', monospace",
    minimumContrastRatio: 4.5,
    scrollback: 5000,
    theme: props.theme
  })
  fitAddon = new FitAddon()
  term.loadAddon(fitAddon)
  term.open(termRef.value)
  term.parser.registerOscHandler(7, data => {
    emit('directory', oscDirectory(data))
    return true
  })
  attachTerminalShortcuts(term)
  fit()

  // 键盘输入 -> 后端（'0' 前缀）
  term.onData((data) => {
    if (connStatus.value === 'connected' && ws?.readyState === WebSocket.OPEN) {
      if (props.host) sendHostInput(ws, data)
      else ws.send('0' + data)
    }
  })

  // 容器尺寸变化自适应并同步 PTY 大小
  resizeObserver = new ResizeObserver(fit)
  resizeObserver.observe(termRef.value)
}

const connect = () => {
  connStatus.value = 'connecting'
  if (props.visible) term.focus()
  term.writeln('\x1b[90m正在连接 ' + title.value + ' ...\x1b[0m')

  if (props.hostToken !== getToken()) {
    connStatus.value = 'closed'
    term.writeln('登录状态已变更，请重新打开终端')
    return
  }
  try {
    ws = new WebSocket(buildWsUrl())
  } catch (error) {
    connStatus.value = 'closed'
    term.writeln('终端连接创建失败，请检查浏览器连接设置后重试')
    console.error('终端 WebSocket 创建失败:', error.name)
    return
  }
  ws.binaryType = 'arraybuffer'

  const ready = () => {
    connStatus.value = 'connected'
    sendResize()
  }
  ws.onopen = () => {
    if (!props.host) return ready()
    // 握手期间若其他标签页切换了账号，不能用新账号打开旧终端。
    if (!props.hostToken || props.hostToken !== getToken()) return ws.close()
    ws.send(JSON.stringify({ hostId: props.host.id, token: props.hostToken, files: true }))
  }
  ws.onmessage = (event) => {
    if (!term) return
    if (props.host && event.data === 'ready') return ready()
    if (typeof event.data === 'string') {
      if (event.data.startsWith('files:')) return emit('files', event.data.slice(6))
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
  if (resizeObserver) { resizeObserver.disconnect(); resizeObserver = null }
  if (ws) {
    ws.onopen = ws.onmessage = ws.onclose = null
    ws.close()
    ws = null
  }
  if (term) { term.dispose(); term = null }
  fitAddon = null
}

watch(() => props.theme, theme => {
  if (term) term.options.theme = theme
})

onMounted(() => {
  initTerminal()
  connect()
})

// 隐藏时保留 WebSocket 和滚动历史，重新显示后再按实际可见尺寸同步 PTY。
watch([() => props.visible, () => props.focusRequest], async () => {
  if (!props.visible) return term.blur()
  await nextTick()
  if (!term || !props.visible) return
  fit()
  term.focus()
})

onBeforeUnmount(teardown)
</script>

<template>
  <div v-show="visible" class="terminal-body" @dragover.prevent="dragOver" @drop.prevent.stop="drop"
    @dragleave="!$event.currentTarget.contains($event.relatedTarget) && (dragging = false)">
    <div ref="termRef" class="terminal-container"></div>
    <div v-if="dragging" class="drop-overlay">松开以确认上传位置 · {{ title }}</div>
  </div>
</template>

<style scoped>
.terminal-body {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: hidden;
  border-radius: 10px;
  background: var(--terminal-bg);
  padding: 0.75rem 1rem;
}

.drop-overlay {
  position: absolute;
  inset: 6px;
  z-index: 10;
  display: grid;
  place-items: center;
  color: white;
  background: #111827dd;
  border: 2px dashed var(--terminal-accent);
  border-radius: 7px;
  pointer-events: none;
}

.terminal-container {
  width: 100%;
  height: 100%;
}

.terminal-container :deep(.xterm-viewport) {
  overscroll-behavior: contain;
}

.terminal-container :deep(.xterm-viewport)::-webkit-scrollbar {
  width: 8px;
}

.terminal-container :deep(.xterm-viewport)::-webkit-scrollbar-track {
  background: var(--terminal-bg);
}

.terminal-container :deep(.xterm-viewport)::-webkit-scrollbar-thumb {
  background: color-mix(in srgb, var(--terminal-accent) 33%, transparent);
  border-radius: 4px;
}

@media (max-width: 600px) {
  .terminal-body { padding: 0.5rem; border-radius: 7px; }
}
</style>
