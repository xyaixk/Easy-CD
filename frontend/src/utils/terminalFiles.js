import { computed, ref } from 'vue'

export function joinPath(directory, name) {
  const path = (directory === '/' ? '' : directory) + '/' + name
  if (!directory.startsWith('/') || /[\\\x00-\x1f\x7f]/.test(path) ||
    path.slice(1).split('/').some(p => !p || p === '.' || p === '..')) {
    throw new Error('路径无效，请选择有效的目录和文件名')
  }
  return path
}

// OSC 7 只是终端上报的路径提示；写入前仍必须确认目标。
export function oscDirectory(data) {
  const match = /^file:\/\/[^/]*(\/.*)$/.exec(data)
  if (!match) return ''
  try {
    const path = decodeURIComponent(match[1]).replace(/\/$/, '') || '/'
    return path === '/' ? '/' : joinPath('/', path.slice(1))
  } catch {
    return ''
  }
}

export function formatBytes(n) {
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB']
  let i = 0
  while (n >= 1024 && i < units.length - 1) { n /= 1024; i++ }
  return Number(n.toFixed(1)) + ' ' + units[i]
}

export function selectedFiles(files) {
  return Array.from(files, file => ({ name: file.webkitRelativePath || file.name, file }))
}

export async function droppedFiles(transfer) {
  // DataTransfer 只在 drop 事件同步阶段可读，先取出所有条目。
  const items = Array.from(transfer.items || []).filter(item => item.kind === 'file')
  const entries = items.map(item => item.webkitGetAsEntry?.())
  if (!entries.some(Boolean)) return selectedFiles(transfer.files)
  if (entries.some(entry => !entry)) throw new Error('部分文件无法读取，请重新选择')
  const result = []
  async function visit(entry, prefix) {
    const name = prefix + entry.name
    if (entry.isFile) {
      const file = await new Promise((resolve, reject) => entry.file(resolve, reject))
      result.push({ name, file })
    } else if (entry.isDirectory) {
      const reader = entry.createReader()
      while (true) {
        const batch = await new Promise((resolve, reject) => reader.readEntries(resolve, reject))
        if (!batch.length) break
        for (const child of batch) await visit(child, name + '/')
      }
    }
  }
  for (const entry of entries) await visit(entry, '')
  return result
}

export function createTransferQueue(transfer) {
  const jobs = ref([])
  const running = new Map()
  const conflict = computed(() => jobs.value.find(job => job.state === 'conflict'))
  const pending = computed(() => jobs.value.filter(job => ['waiting', 'running', 'conflict'].includes(job.state)))
  const percent = computed(() => {
    const active = jobs.value.filter(job => !['skipped', 'cancelled'].includes(job.state))
    const total = active.reduce((sum, job) => sum + job.size, 0)
    if (!total) return active.length && active.every(job => job.state === 'done') ? 100 : 0
    return Math.round(active.reduce((sum, job) => sum + job.loaded, 0) * 100 / total)
  })
  let nextId = 0

  function schedule() {
    if (conflict.value) return
    for (const job of jobs.value) {
      if (running.size >= 2) break
      if (job.state === 'waiting' && !running.has(job.id)) void start(job)
    }
  }

  async function start(job) {
    const controller = new AbortController()
    running.set(job.id, controller)
    Object.assign(job, { state: 'running', loaded: 0, speed: 0, error: '' })
    try {
      const saved = await transfer(job, controller.signal, (loaded, speed) => {
        if (job.state !== 'running') return
        job.loaded = Math.min(job.size, loaded)
        job.speed = speed || 0
      })
      if (!controller.signal.aborted) {
        Object.assign(job, { state: 'done', loaded: job.size, saved, file: null })
      }
    } catch (error) {
      if (controller.signal.aborted) return
      if (error.status === 409 && job.direction === 'upload') {
        job.loaded = 0
        job.state = 'conflict'
        if (job.batch.policy && job.policy === 'ask') resolve(job, job.batch.policy)
      } else {
        job.error = error.message || '传输失败'
        job.state = 'failed'
      }
    } finally {
      running.delete(job.id)
      schedule()
    }
  }

  function enqueue(items, directory, direction, existing) {
    const batch = {}
    const added = items.map(({ file, size, name }) => ({
      id: ++nextId, directory, name, file, direction, batch, policy: 'ask',
      path: joinPath(directory, name), size: file?.size ?? size, loaded: 0,
      state: existing?.has(name) ? 'conflict' : 'waiting'
    }))
    if (!pending.value.length) jobs.value = jobs.value.filter(j => ['failed', 'cancelled'].includes(j.state))
    jobs.value = jobs.value.concat(added)
    schedule()
  }

  function resolve(job, policy) {
    job.policy = policy
    job.state = policy === 'skip' ? 'skipped' : 'waiting'
    if (policy === 'skip') job.file = null
  }

  function resolveConflict(policy, all) {
    const current = conflict.value
    if (!current) return
    if (all) current.batch.policy = policy
    for (const job of jobs.value) {
      if (job === current || (all && job.batch === current.batch && job.state === 'conflict')) resolve(job, policy)
    }
    schedule()
  }

  function cancel(job) {
    job.state = 'cancelled'
    running.get(job.id)?.abort()
  }

  return {
    jobs, pending, conflict, percent, resolveConflict,
    upload: (items, directory, existing) => enqueue(items, directory, 'upload', existing),
    download: (item, directory) => enqueue([item], directory, 'download'),
    cancel(job) { cancel(job); schedule() },
    cancelAll() { pending.value.forEach(cancel) },
    clear() { jobs.value = pending.value },
    retry(job) {
      if (job.policy !== 'rename') job.policy = 'ask'
      job.batch = {}
      job.state = 'waiting'
      schedule()
    }
  }
}
