<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { connectTaskLogs, getTask } from '@/api/task'
import { getToken } from '@/utils/auth'
import { createTaskLogFeed } from '@/utils/taskLogFeed'
import { useBodyScrollLock } from '@/composables/useBodyScrollLock'
import { handleConsoleKeydown } from '@/utils/consoleShortcuts'
import { formatTaskDuration, getTaskStatusLabel, getTaskTypeLabel } from '@/utils/deployTask'

const props = defineProps({
  task: { type: Object, required: true }
})
const emit = defineEmits(['close'])

const dialog = ref(null)
const logView = ref(null)
const detail = ref(null)
const current = computed(() => detail.value ?? props.task)
const error = ref('')
const logText = computed(() => {
  if (detail.value?.commandLog) return detail.value.commandLog
  if (error.value) return '日志加载失败'
  return detail.value ? '暂无命令输出' : '正在加载…'
})
const followLog = ref(true)
const mode = ref('')
const connectionLabel = { connecting: '连接中', live: '实时连接', polling: '轮询刷新' }
const controller = new AbortController()

useBodyScrollLock(true)

const scrollToEnd = () => {
  const view = logView.value
  if (view) view.scrollTop = view.scrollHeight
  followLog.value = true
}

const trackScroll = ({ target }) => {
  followLog.value = target.scrollHeight - target.scrollTop - target.clientHeight < 24
}

const feed = createTaskLogFeed({
  read: () => getTask(props.task.id, controller.signal),
  connect: connectTaskLogs,
  token: getToken,
  onMode: value => { mode.value = value },
  onError: message => { error.value = message },
  onDetail: data => {
    detail.value = data
    nextTick(() => {
      if (followLog.value) scrollToEnd()
    })
  }
})

onMounted(() => {
  dialog.value.showModal()
  feed.start()
})

onBeforeUnmount(() => {
  feed.stop()
  controller.abort()
  dialog.value.close()
})
</script>

<template>
  <Teleport to="body">
    <dialog
      ref="dialog"
      class="task-detail"
      aria-labelledby="task-detail-title"
      @click.self="dialog.close()"
      @close="emit('close')"
    >
      <div class="panel">
        <header>
          <h2 id="task-detail-title">部署任务详情 <span>#{{ task.id }}</span></h2>
          <button type="button" class="close" aria-label="关闭任务详情" @click="dialog.close()">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
              <path d="M6 6l12 12M6 18L18 6"/>
            </svg>
          </button>
        </header>

        <div class="content">
          <div class="summary">
            <span class="type">{{ getTaskTypeLabel(current.taskType) }}</span>
            <h3>{{ current.serviceName }}</h3>
            <span class="status" :class="current.status.toLowerCase()" role="status">
              {{ getTaskStatusLabel(current.status) }}
            </span>
          </div>

          <dl>
            <div><dt>提交人</dt><dd>{{ current.submittedBy || '—' }}</dd></div>
            <div><dt>提交 IP</dt><dd>{{ current.submittedIp || '—' }}</dd></div>
            <div><dt>执行耗时</dt><dd>{{ formatTaskDuration(current.durationMs) || '—' }}</dd></div>
            <div><dt>提交时间</dt><dd>{{ current.createdTime || '—' }}</dd></div>
            <div><dt>开始时间</dt><dd>{{ current.startedTime || '—' }}</dd></div>
            <div><dt>结束时间</dt><dd>{{ current.finishedTime || '—' }}</dd></div>
          </dl>

          <p v-if="current.errorMsg" class="error"><strong>失败原因</strong>{{ current.errorMsg }}</p>
          <div v-if="error" class="error" role="alert">
            任务详情加载失败：{{ error }}
            <button type="button" @click="feed.start">重试</button>
          </div>

          <div class="console">
            <div class="toolbar">
              <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                <path d="m4 5 7 7-7 7M13 19h8"/>
              </svg>
              <h3 id="task-log-title">执行日志</h3>
              <button v-if="!followLog" type="button" @click="scrollToEnd">跳至末尾 ↓</button>
              <span v-if="connectionLabel[mode]" class="connection" :class="mode">{{ connectionLabel[mode] }}</span>
            </div>
            <pre
              ref="logView"
              tabindex="0"
              autofocus
              aria-labelledby="task-log-title"
              @keydown="handleConsoleKeydown"
              @scroll="trackScroll"
            >{{ logText }}</pre>
          </div>
        </div>
      </div>
    </dialog>
  </Teleport>
</template>

<style scoped>
.task-detail {
  width: min(940px, 94vw);
  max-width: none;
  max-height: 90dvh;
  margin: auto;
  border: 0;
  border-radius: 16px;
  background: var(--bg-secondary);
  color: var(--text-primary);
  box-shadow: 0 20px 60px rgb(15 23 42 / 28%);
  overflow: hidden;
}

.task-detail::backdrop {
  background: rgb(15 23 42 / 45%);
  backdrop-filter: blur(3px);
}

.panel {
  display: flex;
  flex-direction: column;
  max-height: 90dvh;
}

header, .summary, .toolbar {
  display: flex;
  align-items: center;
  gap: 0.7rem;
}

header {
  justify-content: space-between;
  padding: 0.85rem 1.5rem;
  border-bottom: 1px solid var(--border-color);
}

h2 { font-size: 1.05rem; }
h2 span {
  margin-left: 0.4rem;
  font-size: 0.9rem;
  font-weight: 500;
  color: var(--text-secondary);
}

button {
  background: transparent;
  color: inherit;
}

button:focus-visible, pre:focus-visible {
  outline: 2px solid var(--primary-color);
  outline-offset: -2px;
}

.close {
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  flex-shrink: 0;
  border-radius: 7px;
  color: var(--text-secondary);
}

.close:hover {
  color: var(--primary-color);
  background: var(--bg-hover);
}

.content {
  display: flex;
  flex-direction: column;
  padding: 1.25rem 1.5rem 1.5rem;
  overflow-y: auto;
  overscroll-behavior: contain;
  overflow-wrap: anywhere;
}

.summary, dl, .error, .toolbar { flex-shrink: 0; }

.summary h3 {
  font-size: 1.15rem;
  line-height: 1.35;
}

.type, .status {
  flex-shrink: 0;
  font-size: 0.78rem;
  font-weight: 600;
  padding: 0.15rem 0.6rem;
  border-radius: 5px;
  color: var(--primary-hover);
  background: var(--primary-light);
}

.status {
  margin-left: auto;
  border-radius: 999px;
  color: var(--text-secondary);
  background: color-mix(in srgb, currentColor 10%, transparent);
}

.status.success { color: #047857; }
.status.failed { color: #b91c1c; }
.status.running { color: #b45309; }

dl {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0.8rem 1rem;
  margin: 1rem 0 1.25rem;
  font-variant-numeric: tabular-nums;
}

dt {
  font-size: 0.75rem;
  color: var(--text-secondary);
}

dd { font-size: 0.875rem; }

.error {
  padding: 0.65rem 0.9rem;
  margin-bottom: 1rem;
  border-radius: 8px;
  background: color-mix(in srgb, var(--danger-color) 8%, transparent);
  color: #b91c1c;
  font-size: 0.85rem;
  white-space: pre-wrap;
}

.error strong { margin-right: 0.65rem; }
.error button, .toolbar button { text-decoration: underline; }

.console {
  display: flex;
  flex-direction: column;
  min-height: 11.5rem;
  overflow: hidden;
  border-radius: 10px;
  background: #0f172a;
  color: #e2e8f0;
}

.toolbar {
  padding: 0.55rem 1rem;
  background: #1e293b;
  gap: 0.5rem;
}

.toolbar h3 {
  margin-right: auto;
  font-size: 0.82rem;
}

.toolbar span, .toolbar button {
  color: #cbd5e1;
  font-size: 0.75rem;
}

.connection::before {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 0.35rem;
  border-radius: 50%;
  vertical-align: middle;
  background: var(--text-tertiary);
}

.connection.live::before { background: #34d399; }
.connection.polling::before { background: #fbbf24; }

pre {
  flex: 1 1 auto;
  min-height: 0;
  max-height: min(48dvh, 520px);
  overflow: auto;
  scrollbar-width: thin;
  scrollbar-color: #64748b transparent;
  padding: 0.9rem 1rem;
  white-space: pre-wrap;
  font: 0.82rem/1.65 Consolas, 'Courier New', monospace;
}

@media (max-width: 620px) {
  header, .content { padding: 0.9rem; }
  dl {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    margin: 0.75rem 0;
    gap: 0.5rem;
  }
  dd { font-size: 0.8rem; }
  .error { margin-bottom: 0.75rem; }
  pre { padding: 0.75rem; }
  .summary h3 { font-size: 1rem; }
  .summary { gap: 0.45rem; }
}
</style>
