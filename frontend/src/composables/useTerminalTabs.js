import { computed, ref, shallowRef } from 'vue'

function targetKey({ host, serviceId, replica }, environmentId) {
  const target = host ? `host:${host.id}` : `container:${serviceId}:${replica.id}`
  return `${environmentId}:${target}`
}

export function useTerminalTabs(currentEnvironmentId) {
  const tabs = shallowRef([])
  const expanded = ref(false)
  const activeId = ref(null)
  const active = computed(() => tabs.value.find(tab => tab.id === activeId.value) ?? null)
  let nextId = 0

  function findTab(target, environmentId = currentEnvironmentId.value) {
    const key = targetKey(target, environmentId)
    const matches = tabs.value.filter(tab => tab.key === key)
    const live = matches.filter(tab => tab.status !== 'closed')
    const candidates = live.length ? live : matches
    return candidates.find(tab => tab.id === activeId.value) ?? candidates[0]
  }

  function select(id) {
    activeId.value = id
    expanded.value = true
  }

  function open(target, independent = false, environmentId = currentEnvironmentId.value) {
    const existing = findTab(target, environmentId)
    if (!independent && existing) return select(existing.id)

    const key = targetKey(target, environmentId)
    const siblings = tabs.value.filter(tab => tab.key === key)
    const number = (siblings.at(-1)?.number ?? 0) + 1
    const { host, replica } = target
    const title = host ? host.hostname || host.ip : replica.name || replica.id
    const tab = {
      id: ++nextId, key, environmentId, target, number, title, revision: 0, status: 'connecting'
    }
    tabs.value = [...tabs.value, tab]
    select(tab.id)
  }

  function close(id) {
    const index = tabs.value.findIndex(tab => tab.id === id)
    if (index < 0) return
    tabs.value = tabs.value.filter(tab => tab.id !== id)
    if (activeId.value === id) {
      activeId.value = (tabs.value[index] ?? tabs.value.at(-1))?.id ?? null
    }
    if (!tabs.value.length) expanded.value = false
  }

  function updateTab(id, changes) {
    tabs.value = tabs.value.map(tab => tab.id === id ? { ...tab, ...changes } : tab)
  }

  function setStatus(id, status) {
    updateTab(id, status === 'closed' ? { status, fileSession: null, cwd: '' } : { status })
  }

  function reconnect(id) {
    const tab = tabs.value.find(item => item.id === id)
    if (tab?.status !== 'closed') return
    tabs.value = tabs.value.map(item => item === tab
      ? { ...tab, status: 'connecting', revision: tab.revision + 1 }
      : item)
    select(id)
  }

  function closeBlocked(blocked) {
    for (const { id, target, environmentId } of tabs.value) {
      if (String(environmentId) !== String(currentEnvironmentId.value)) continue
      if (!target.host && blocked.has(String(target.serviceId))) close(id)
    }
  }

  return { tabs, active, expanded, findTab, open, select, close, setStatus, updateTab, reconnect, closeBlocked }
}
