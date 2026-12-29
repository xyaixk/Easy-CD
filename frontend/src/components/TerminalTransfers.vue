<script setup>
import { computed, ref } from 'vue'
import { formatBytes } from '@/utils/terminalFiles'

const props = defineProps({ queue: { type: Object, required: true } })
const { jobs, pending, conflict, percent, retry, cancel, cancelAll, resolveConflict, clear } = props.queue
const done = computed(() => jobs.value.filter(job => job.state === 'done').length)
const applyAll = ref(false)
const states = {
  waiting: '排队中', running: '传输中', done: '已完成', failed: '失败',
  conflict: '等待处理', cancelled: '已取消', skipped: '已跳过'
}

function decide(policy) {
  resolveConflict(policy, applyAll.value)
  applyAll.value = false
}
</script>

<template>
  <section class="transfers">
    <div v-if="!jobs.length" class="empty">暂无传输任务</div>
    <template v-else>
      <div class="tools">
        <span>已完成 {{ done }} / {{ jobs.length }}</span>
        <progress :value="percent" max="100" /> {{ percent }}%
        <button v-if="pending.length" type="button" @click="cancelAll">全部取消</button>
        <button v-else type="button" @click="clear">清空记录</button>
      </div>
      <div v-if="conflict" class="conflict">
        <b :title="conflict.path">已存在：{{ conflict.path }}</b>
        <div class="options">
          <label><input v-model="applyAll" type="checkbox" /> 本批同名文件</label>
          <button type="button" @click="decide('skip')">跳过</button>
          <button type="button" @click="decide('rename')">自动重命名</button>
          <button type="button" class="overwrite" @click="decide('overwrite')">覆盖</button>
        </div>
      </div>
      <div class="rows">
        <div v-for="job in jobs" :key="job.id" class="job">
          <div class="meta">
            <span>{{ job.direction === 'upload' ? '↑ 上传' : '↓ 下载' }}</span>
            <strong :title="job.saved || job.path">{{ job.saved || job.path }}</strong>
            <span>{{ formatBytes(job.size) }}</span>
            <span :class="{ error: job.state === 'failed' }">{{ states[job.state] }}</span>
            <button v-if="['failed', 'cancelled'].includes(job.state)" type="button" @click="retry(job)">重试</button>
            <button v-else-if="['running', 'waiting', 'conflict'].includes(job.state)" type="button" @click="cancel(job)">取消</button>
          </div>
          <div v-if="job.state === 'running'" class="progress">
            <progress :value="job.loaded" :max="job.size || 1" />
            {{ Math.floor(job.loaded * 100 / (job.size || 1)) }}%
            <span v-if="job.speed">{{ formatBytes(job.speed) }}/s</span>
          </div>
          <div v-if="job.state === 'failed'" class="error">{{ job.error }}</div>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.transfers { display: flex; flex-direction: column; min-height: 0; flex: 1; }
.tools, .meta, .progress, .options { display: flex; align-items: center; gap: 10px; }
.tools { padding: 10px 0; color: var(--text-primary); font-weight: 600; }
button {
  padding: 5px 8px;
  background: transparent;
  color: var(--primary-color);
  border-radius: 6px;
  font-weight: 600;
  font-size: 12px;
}
button:hover { background: var(--primary-light); }
button:focus-visible { outline: 2px solid var(--primary-color); }
progress { flex: 1; min-width: 0; height: 6px; accent-color: var(--primary-color); }
.rows { min-height: 0; overflow-y: auto; overscroll-behavior: contain; }
.job { border-top: 1px solid var(--border-color); padding: 9px 0; }
.meta { min-height: 26px; }
strong, b { display: block; overflow: hidden; text-overflow: ellipsis; }
strong { flex: 1; color: var(--text-primary); font-weight: 500; }
.empty { margin: auto; }
.conflict { background: #fff7e7; padding: 9px 12px; color: #854d0e; border-radius: 6px; }
.options { margin-top: 4px; flex-wrap: wrap; gap: 4px; }
.options label { margin-right: auto; }
.error, .overwrite { color: #be3131; white-space: normal; overflow-wrap: anywhere; }
@media (max-width: 520px) {
  .meta, .tools { gap: 4px; }
  .meta > span:first-child { display: none; }
  .options label { width: 100%; }
}
</style>
