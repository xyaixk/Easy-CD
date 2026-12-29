<script setup>
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { createTerminalFileApi } from '@/api/terminalFiles'
import { createTransferQueue, droppedFiles, formatBytes, joinPath, selectedFiles } from '@/utils/terminalFiles'
import TerminalTransfers from './TerminalTransfers.vue'

const props = defineProps({
  tab: { type: Object, required: true },
  visible: Boolean,
  environmentName: String,
  token: String
})

const api = createTerminalFileApi(props.tab.fileSession, props.token || '')
const queue = createTransferQueue(api.transfer)
const { jobs, pending, conflict, percent } = queue
const failed = computed(() => jobs.value.filter(job => job.state === 'failed').length)
const root = ref(null)
const trigger = ref(null)
const filePicker = ref(null)
const folderPicker = ref(null)
const pathInput = ref(null)
const anchor = ref(0)
const open = ref(false)
const view = ref('files')
const directory = ref('')
const draft = ref('')
const entries = shallowRef([])
const error = ref('')
const editing = ref(false)
const loading = ref(false)
const dragging = ref(false)
const staged = shallowRef(null)
const destination = ref('')
const needsDirectory = ref(false)
const crumbs = computed(() => directory.value.split('/').filter(Boolean))
const pathTo = count => '/' + crumbs.value.slice(0, count).join('/')
const totalSize = computed(() => staged.value?.reduce((sum, item) => sum + item.file.size, 0))
let request
let disposed = false

async function browse(path) {
  request?.abort()
  const controller = new AbortController()
  request = controller
  loading.value = true
  error.value = ''
  editing.value = false
  try {
    const data = await api.list(path, controller.signal)
    if (controller.signal.aborted) return
    if (!Array.isArray(data.entries) || !data.path) throw new Error('目录响应无效')
    directory.value = data.path
    entries.value = data.entries.sort((a, b) => Number(b.type === 'directory') - Number(a.type === 'directory') ||
      a.name.localeCompare(b.name, 'zh-CN', { numeric: true }))
  } catch (e) {
    if (!controller.signal.aborted) error.value = e.message
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

function show() {
  const dock = root.value.closest('.terminal-dock')
  anchor.value = trigger.value.getBoundingClientRect().left - dock.getBoundingClientRect().left
  const stats = dock.querySelector('.terminal-stats')
  if (stats) stats.open = false
  open.value = true
}

function toggle() {
  if (open.value) { open.value = false; return }
  show()
  if (conflict.value || failed.value) view.value = 'queue'
  if (view.value === 'files' && !staged.value) browse(directory.value || props.tab.cwd || '')
}

function dismiss(event) {
  if (event.type === 'keydown' && event.key !== 'Escape') return
  if (event.type === 'pointerdown' && root.value.contains(event.target)) return
  open.value = false
  if (event.type === 'keydown') trigger.value.focus()
}

watch(open, (active, _, cleanup) => {
  if (!active) return
  document.addEventListener('pointerdown', dismiss)
  document.addEventListener('keydown', dismiss)
  cleanup(() => {
    document.removeEventListener('pointerdown', dismiss)
    document.removeEventListener('keydown', dismiss)
    dragging.value = false
    editing.value = false
  })
})

watch(() => props.visible, visible => { if (!visible) open.value = false })
watch(() => pending.value.length, count => {
  if (!count && open.value && view.value === 'files' && directory.value) browse(directory.value)
})
onBeforeUnmount(() => {
  disposed = true
  request?.abort()
  queue.cancelAll()
})

async function editPath() {
  draft.value = directory.value || '/'
  editing.value = true
  await nextTick()
  pathInput.value?.select()
}

function stage(items, path) {
  if (disposed) return
  if (!items.length) throw new Error('没有可上传的文件，空文件夹不会单独上传')
  if (staged.value) throw new Error('请先处理当前待确认的上传')
  error.value = ''
  staged.value = items
  destination.value = path || directory.value
  needsDirectory.value = !path
}

function choose(event) {
  try {
    if (event.target.files.length) stage(selectedFiles(event.target.files), directory.value)
  } catch (e) {
    error.value = e.message
  } finally {
    event.target.value = ''
  }
}

async function drop(data, terminal = false) {
  dragging.value = false
  const target = terminal ? props.tab.cwd : directory.value
  show()
  view.value = 'files'
  try {
    stage(await droppedFiles(data), target)
  } catch (e) {
    error.value = e.message
  }
}
defineExpose({ id: props.tab.id, drop })

function confirmUpload() {
  try {
    const path = destination.value.replace(/\/$/, '') || '/'
    if (!destination.value.startsWith('/')) throw new Error('请输入绝对目录路径')
    const existing = path === directory.value
      ? new Set(entries.value.filter(entry => entry.type === 'file').map(entry => entry.name))
      : null
    queue.upload(staged.value, path, existing)
    staged.value = null
    error.value = ''
    view.value = 'queue'
  } catch (e) {
    error.value = e.message
  }
}

function showFiles() {
  staged.value = null
  view.value = 'files'
  browse(directory.value || props.tab.cwd || '')
}

function selectEntry(entry) {
  try {
    if (entry.type === 'directory') return browse(joinPath(directory.value, entry.name))
    queue.download(entry, directory.value)
    view.value = 'queue'
  } catch (e) {
    error.value = e.message
  }
}

function modified(time) {
  const date = new Date(time)
  const pad = value => String(value).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}
</script>

<template>
  <div ref="root" v-show="visible" class="terminal-files">
    <button ref="trigger" type="button" class="file-trigger" :class="{ open }"
      aria-label="文件系统" :aria-expanded="open" @click="toggle">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
        <path d="M2 6a2 2 0 0 1 2-2h6l3 3h7a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2z"/>
      </svg>
      <span class="trigger-text">文件系统</span>
      <span v-if="conflict || failed" class="alert">{{ conflict ? '待处理' : failed + ' 失败' }}</span>
      <span v-else-if="pending.length">{{ percent }}%</span>
      <svg v-else width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
        <path :d="open ? 'm6 9 6 6 6-6' : 'm6 15 6-6 6 6'" />
      </svg>
    </button>
    <section v-if="open" class="file-panel" :style="{ '--anchor': anchor + 'px' }"
      role="dialog" aria-label="终端文件系统" @dragover.stop.prevent="dragging = $event.dataTransfer.types.includes('Files')"
      @dragleave="!$event.currentTarget.contains($event.relatedTarget) && (dragging = false)"
      @drop.stop.prevent="drop($event.dataTransfer)">
      <header>
        <b>文件系统</b><span class="environment">{{ environmentName }}</span>
        <span class="identity" :title="tab.title">{{ tab.target.host ? 'SSH' : '容器' }} / {{ tab.title }}</span>
        <button type="button" aria-label="关闭文件系统" class="close" @click="open = false">×</button>
      </header>
      <p v-if="error" role="alert">{{ error }}</p>
      <template v-if="staged">
        <div class="confirmation">
          <label>上传到<input v-model="destination" aria-label="上传目标目录" placeholder="请输入绝对路径，如 /opt/app" /></label>
          <p v-if="needsDirectory" class="alert">终端未报告当前路径，请核对或填写目标目录。</p>
          <div class="staged-list">
            <div v-for="(item, index) in staged" :key="index">
              <span>{{ item.name }}</span><span>{{ formatBytes(item.file.size) }}</span>
            </div>
          </div>
          <div class="actions">
            <span>{{ staged.length }} 个文件 · {{ formatBytes(totalSize) }}</span>
            <button type="button" @click="showFiles">取消</button>
            <button type="button" class="primary" @click="confirmUpload">确认上传</button>
          </div>
        </div>
      </template>
      <template v-else>
        <nav>
          <button type="button" :aria-pressed="view === 'files'" @click="showFiles">文件列表</button>
          <button type="button" :aria-pressed="view === 'queue'" @click="view = 'queue'">
            传输队列 {{ pending.length || '' }}
          </button>
          <template v-if="view === 'files'">
            <button type="button" class="return" :title="tab.cwd || '终端未报告当前目录，打开连接默认目录'"
              @click="browse(tab.cwd || '')">{{ tab.cwd ? '回到终端目录' : '默认目录' }}</button>
            <button type="button" @click="browse(directory)">刷新</button>
          </template>
        </nav>
        <TerminalTransfers v-if="view === 'queue'" :queue="queue" />
        <template v-else>
          <div class="toolbar">
            <div class="path">
              <button type="button" title="上级目录" :disabled="!crumbs.length" @click="browse(pathTo(crumbs.length - 1))">↑</button>
              <input v-if="editing" ref="pathInput" v-model="draft" aria-label="当前目录" @keydown.enter="browse(draft)"
                @keydown.esc.stop="editing = false" @blur="editing = false" />
              <template v-else>
                <div class="crumbs">
                  <button type="button" @click="browse('/')">/</button>
                  <button v-for="(name, i) in crumbs" :key="i" type="button" @click="browse(pathTo(i + 1))">{{ name }}</button>
                </div>
                <button type="button" title="编辑路径" @click="editPath">编辑</button>
              </template>
            </div>
            <button type="button" class="primary" :disabled="loading || !directory" @click="filePicker.click()">↑ 上传文件</button>
            <button type="button" class="folder-upload" :disabled="loading || !directory" @click="folderPicker.click()">上传文件夹</button>
          </div>
          <div class="file-row columns"><span>名称</span><span>大小</span><span>修改时间</span><span>操作</span></div>
          <div class="file-list">
            <div v-if="loading || !entries.length" class="empty">
              {{ loading ? '读取目录中…' : directory ? '目录为空，可拖入文件' : '请选择可访问的目录' }}
            </div>
            <div v-for="entry in entries" v-else :key="entry.name" class="file-row">
              <button type="button" class="name" :class="entry.type" :title="entry.name" :disabled="entry.type !== 'directory'"
                @click="selectEntry(entry)"><span>{{ entry.name }}</span></button>
              <span>{{ entry.type === 'file' ? formatBytes(entry.size) : '—' }}</span>
              <span>{{ modified(entry.modified) }}</span>
              <button v-if="entry.type !== 'other'" type="button" @click="selectEntry(entry)">
                {{ entry.type === 'directory' ? '打开' : '↓ 下载' }}
              </button>
              <span v-else>—</span>
            </div>
          </div>
          <button v-if="jobs.length" type="button" class="summary" @click="view = 'queue'">
            {{ conflict ? '同名文件待处理' : failed ? failed + ' 项失败' : pending.length ? '传输中' : '查看传输记录' }}
            <progress :value="percent" max="100" /> {{ percent }}%
          </button>
        </template>
      </template>
      <div v-if="dragging" class="drop-hint">松开以确认上传至 {{ directory || '指定目录' }}</div>
    </section>
    <input ref="filePicker" type="file" multiple hidden @change="choose" />
    <input ref="folderPicker" type="file" webkitdirectory multiple hidden @change="choose" />
  </div>
</template>

<style scoped src="./TerminalFiles.css"></style>
