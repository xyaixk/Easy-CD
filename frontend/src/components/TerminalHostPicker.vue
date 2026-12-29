<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps({
  hosts: { type: Array, required: true },
  environmentName: String,
  findTab: { type: Function, required: true },
  anchor: { type: Object, required: true }
})
const emit = defineEmits(['open', 'reconnect', 'close'])
const dialog = ref(null)
const above = props.anchor.top > window.innerHeight / 2
const anchorStyle = {
  '--anchor': props.anchor.left + 'px',
  [above ? 'bottom' : 'top']: `min(50dvh, ${(above ? window.innerHeight - props.anchor.top : props.anchor.bottom) + 18}px)`
}
const query = ref('')
const rows = computed(() => {
  const key = query.value.trim().toLowerCase()
  return props.hosts
    .filter(host => [host.hostname, host.ip].some(value => value?.toLowerCase().includes(key)))
    .map(host => ({ host, tab: props.findTab({ host }) }))
})

function choose(row) {
  if (!row) return
  if (row.tab?.status === 'closed') emit('reconnect', row.tab)
  else emit('open', { host: row.host })
}

onMounted(() => dialog.value.showModal())
onBeforeUnmount(() => dialog.value.close())
</script>

<template>
  <dialog ref="dialog" class="picker-mask" aria-label="选择宿主机" @click.self="emit('close')" @cancel.prevent="emit('close')">
    <section class="picker" :style="anchorStyle">
      <header>
        <strong>选择宿主机</strong>
        <span>{{ environmentName }}</span>
        <button type="button" aria-label="关闭主机列表" @click="emit('close')">×</button>
      </header>
      <input autofocus v-model="query" type="search" placeholder="搜索主机名或 IP"
        aria-label="搜索主机名或 IP" @keydown.enter.prevent="choose(rows[0])" />
      <div class="host-list">
        <div v-for="row in rows" :key="row.host.id" class="host-row">
          <button type="button" class="host" @click="choose(row)">
            <span class="indicator" :class="row.tab?.status"></span>
            <span class="identity">
              <strong>{{ row.host.hostname || row.host.ip }}</strong>
              <small v-if="row.host.hostname">{{ row.host.ip }}</small>
            </span>
            <span class="action">{{ row.tab?.status === 'closed' ? '重新连接' : row.tab ? '切换页签' : '连接' }}</span>
          </button>
          <button v-if="row.tab" type="button" class="extra"
            :aria-label="`为 ${row.host.hostname || row.host.ip} 新建独立会话`"
            @click="emit('open', { host: row.host }, true)">＋ 新会话</button>
        </div>
        <p v-if="!rows.length">{{ query ? '没有匹配的宿主机' : '当前环境暂无可用宿主机' }}</p>
      </div>
      <small class="hint">容器终端请从服务副本列表打开。</small>
    </section>
  </dialog>
</template>

<style scoped>
.picker-mask {
  position: fixed;
  inset: 0;
  margin: 0;
  width: 100%;
  height: 100%;
  max-width: none;
  max-height: none;
  border: none;
  background: transparent;
  overscroll-behavior: contain;
}
.picker-mask::backdrop { background: #0f172a14; }
.picker {
  position: absolute;
  left: clamp(12px, var(--anchor), 100% - 484px);
  width: min(472px, 100% - 24px);
  max-height: calc(50dvh - 20px);
  display: flex;
  flex-direction: column;
  padding: 14px;
  border: 1px solid var(--border-color);
  border-radius: 12px;
  background: white;
  color: var(--text-primary);
  box-shadow: 0 8px 32px #0f172a33;
}
header, .host-row, .host {
  display: flex;
  align-items: center;
  gap: 10px;
}
header { margin-bottom: 10px; }
header > span {
  color: var(--primary-color);
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
}
button {
  background: none;
  color: inherit;
  border-radius: 6px;
  flex-shrink: 0;
}
button:focus-visible, input:focus { outline: 2px solid var(--primary-color); }
header button { font-size: 20px; width: 28px; }
input {
  padding: 9px 12px;
  border: 1px solid var(--border-color);
  border-radius: 7px;
  background: var(--bg-primary);
  font-size: 14px;
}
.host-list {
  overflow-y: auto;
  overscroll-behavior: contain;
  margin-top: 8px;
}
.host-row { border-bottom: 1px solid var(--border-color); }
.host-row:last-child { border: 0; }
.host {
  flex: 1;
  min-width: 0;
  padding: 9px 6px;
  text-align: left;
}
.indicator {
  width: 8px;
  height: 8px;
  flex: none;
  border: 1px solid #94a3b8;
  border-radius: 50%;
}
.connected { background: #10b981; border: none; }
.connecting { background: #f59e0b; border: none; }
.identity { flex: 1; min-width: 0; }
.identity > * {
  display: block;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
small, p { font-size: 12px; color: var(--text-secondary); }
.hint { padding-top: 10px; }
p { text-align: center; padding: 20px; }
.action, .extra { color: var(--primary-color); font-weight: 600; }
.extra { padding: 8px; border: 1px solid var(--border-color); }
button:hover { background: var(--bg-hover); }
@media (max-height: 560px), (max-width: 600px) {
  .picker-mask[open] { display: grid; place-items: center; padding: 12px; }
  .picker { position: static; max-height: calc(100dvh - 24px); width: min(472px, 100%); }
}
@media (max-width: 420px) {
  .host-row, .host { gap: 6px; }
  .action, .extra { font-size: 12px; }
  .extra { padding: 6px; }
}
</style>
