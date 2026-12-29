<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { getHost, getReplicaMetricSummary } from '@/api/monitor'
import { findTerminalHost, terminalMetrics } from '@/utils/terminalStats'

const props = defineProps({
  tab: { type: Object, required: true },
  environmentName: { type: String, required: true },
  current: Boolean,
  hosts: { type: Array, required: true }
})

const details = ref(null)
const remote = shallowRef(null)
const failure = ref('')
const useHostList = computed(() => props.current && !!props.tab.target.host)
const sample = computed(() => useHostList.value ? findTerminalHost(props.tab, props.hosts) : remote.value)
const metrics = computed(() => terminalMetrics(props.tab.target, sample.value))
const load = computed(() => [sample.value?.load1, sample.value?.load5, sample.value?.load15]
  .map(value => value ?? '—').join(' / '))

// 当前环境的主机复用监控栏采样。只有跨环境 SSH 和容器需要独立查询。
watch(useHostList, (local, _, onCleanup) => {
  remote.value = null
  failure.value = ''
  if (local) return
  const { host, replica } = props.tab.target
  let stopped = false
  let timer
  onCleanup(() => {
    stopped = true
    clearTimeout(timer)
  })
  async function refresh() {
    try {
      const data = host ? await getHost(host.id) : await getReplicaMetricSummary(replica.id)
      if (stopped) return
      remote.value = host ? findTerminalHost(props.tab, [data]) : data
      failure.value = ''
    } catch (error) {
      if (stopped) return
      remote.value = null
      failure.value = error.message || '统计刷新失败'
    }
    if (!stopped) timer = setTimeout(refresh, 5000)
  }
  void refresh()
}, { immediate: true })

watch(details, (panel, _, onCleanup) => {
  if (!panel) return
  function dismiss(event) {
    if (!panel.open) return
    if (event.type === 'keydown' && event.key !== 'Escape') return
    if (event.type === 'pointerdown' && panel.contains(event.target)) return
    panel.open = false
  }
  document.addEventListener('pointerdown', dismiss)
  document.addEventListener('keydown', dismiss)
  onCleanup(() => {
    document.removeEventListener('pointerdown', dismiss)
    document.removeEventListener('keydown', dismiss)
  })
})
</script>

<template>
  <details ref="details" class="terminal-stats" @keydown.tab="details.open = false">
    <summary title="统计详情">
      <span class="inline-metrics">
        <span v-for="item in metrics" :key="item.label">{{ item.label }} <b>{{ item.value }}</b></span>
      </span>
      <span class="stats-label">统计<span>详情</span></span>
      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
        <path d="m6 15 6-6 6 6" />
      </svg>
    </summary>
    <section class="stats-panel" aria-label="统计详情">
      <header>
        <b>{{ tab.target.host ? '主机' : '容器' }} · {{ environmentName }}</b>
        <span :title="tab.title">{{ tab.title }}</span>
      </header>
      <div v-for="item in metrics" :key="item.label" class="stat-line">
        <span>{{ item.label === '磁盘' ? '根分区 /' : item.label }}</span>
        <span>{{ item.hint }}</span>
        <b>{{ item.value }}</b>
      </div>
      <div v-if="tab.target.host" class="stat-line">
        <span>负载 (1 / 5 / 15 分钟)</span><b>{{ load }}</b>
      </div>
      <p v-if="failure" class="error">{{ failure }}</p>
      <p v-else-if="metrics.every(item => item.value === '—')">暂无监控数据</p>
      <p v-else-if="sample?.collectedTime">最近采样 {{ String(sample.collectedTime).replace('T', ' ') }}</p>
    </section>
  </details>
</template>

<style scoped>
.terminal-stats {
  position: relative;
  flex: none;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
summary, .inline-metrics, header, .stat-line {
  display: flex;
  align-items: center;
}
summary {
  gap: 6px;
  height: 30px;
  padding: 0 6px;
  cursor: pointer;
  list-style: none;
  border-radius: 6px;
}
summary::-webkit-details-marker { display: none; }
summary:hover, details[open] summary { background: var(--bg-hover); }
summary:focus-visible { outline: 2px solid var(--primary-color); }
details[open] svg { transform: rotate(180deg); }
.inline-metrics {
  gap: 18px;
  padding: 0 16px;
  margin-right: 8px;
  border-inline: 1px solid var(--border-color);
  line-height: 1.2;
}
b { color: var(--text-primary); font-weight: 600; }
.inline-metrics b { margin-left: 4px; }
.stats-label { font-weight: 600; }
.stats-panel {
  position: absolute;
  bottom: calc(100% + 10px);
  left: 0;
  width: 340px;
  max-height: calc(100dvh - 94px);
  overflow: auto;
  overscroll-behavior: contain;
  padding: 12px 16px;
  border: 1px solid var(--border-color);
  border-radius: 10px;
  background: var(--bg-secondary);
  box-shadow: 0 6px 24px #0f172a26;
}
header, .stat-line { justify-content: space-between; gap: 8px; }
header { padding-bottom: 8px; margin-bottom: 6px; border-bottom: 1px solid var(--border-color); }
header > * { overflow: hidden; text-overflow: ellipsis; }
.stat-line { padding: 4px 0; }
.stat-line b { text-align: right; }
p { margin-top: 6px; white-space: normal; overflow-wrap: anywhere; }
.error { color: var(--danger-color); }
@media (max-width: 1050px) {
  .terminal-stats { position: static; }
  .stats-panel { left: auto; right: 6px; bottom: 42px; width: min(340px, 100% - 12px); }
}
@media (max-width: 900px) {
  .inline-metrics { display: none; }
}
@media (max-width: 640px) {
  .stats-label span { display: none; }
  summary { gap: 2px; padding: 0 2px; }
  .stats-panel { padding-inline: 10px; }
  .stat-line { white-space: normal; }
}
</style>
