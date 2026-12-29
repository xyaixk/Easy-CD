import { isActiveTask } from './deployTask.js'

const POLL_MS = 2000
const HEARTBEAT_TIMEOUT_MS = 45000
const RETRY_MS = [1000, 2000, 4000, 8000, 15000]

// HTTP 提供完整快照与最终状态。每次重连先取快照，再从同一版本的 UTF-16 偏移开始订阅。
export function createTaskLogFeed({ read, connect, token, onDetail, onMode, onError }) {
  let detail
  let socket
  let timer
  let retryAt = 0
  let lastRead = 0
  let live = false
  let failures = 0
  let stopped = false
  let reading = false

  function disconnect() {
    clearTimeout(timer)
    const ws = socket
    socket = null
    if (ws) {
      ws.onopen = ws.onmessage = ws.onerror = ws.onclose = null
      ws.close()
    }
  }

  function fallback(force = false) {
    disconnect()
    if (stopped) return
    const delay = RETRY_MS[Math.min(failures++, RETRY_MS.length - 1)]
    retryAt = Date.now() + delay
    onMode('polling')
    // 刚读完快照就被拒绝时，不再紧接着下载同一份大日志。
    const remaining = POLL_MS - (Date.now() - lastRead)
    if (force || live || remaining <= 0) void poll()
    else timer = setTimeout(poll, Math.min(delay, remaining))
  }

  function watchConnection(timeout) {
    clearTimeout(timer)
    timer = setTimeout(fallback, timeout)
  }

  function consume(frame) {
    if (frame.type === 'sync') {
      fallback(true)
      return
    }
    if (frame.type !== 'heartbeat') {
      const base = frame.reset ? '' : (detail.commandLog || '')
      if (typeof frame.text !== 'string' || !Number.isInteger(frame.revision)
          || frame.offset !== base.length || (!frame.reset && frame.revision !== detail.logRevision)) {
        fallback(true)
        return
      }
      detail = { ...detail, commandLog: base + frame.text, logRevision: frame.revision }
      onDetail(detail)
      failures = 0
      live = true
      onMode('live')
    }
    watchConnection(HEARTBEAT_TIMEOUT_MS)
  }

  function subscribe() {
    live = false
    onMode('connecting')
    try {
      const ws = connect()
      socket = ws
      watchConnection(POLL_MS)
      ws.onopen = () => {
        if (socket !== ws) return
        try {
          ws.send(JSON.stringify({
            taskId: detail.id,
            token: token(),
            offset: detail.commandLog?.length ?? 0,
            revision: detail.logRevision
          }))
        } catch {
          fallback()
        }
      }
      ws.onmessage = event => {
        if (socket !== ws) return
        let frame
        try {
          frame = JSON.parse(event.data)
        } catch {
          fallback()
          return
        }
        if (frame && typeof frame === 'object') consume(frame)
        else fallback()
      }
      ws.onclose = ws.onerror = () => {
        if (socket === ws) fallback()
      }
    } catch {
      fallback()
    }
  }

  async function poll() {
    if (stopped || reading || socket) return
    clearTimeout(timer)
    reading = true
    try {
      const data = await read()
      if (stopped) return
      lastRead = Date.now()
      detail = data
      onError('')
      onDetail(detail)
    } catch (err) {
      if (stopped) return
      onError(err.message || '请求失败')
      onMode('polling')
      timer = setTimeout(poll, POLL_MS)
      return
    } finally {
      reading = false
    }

    if (!isActiveTask(detail)) {
      onMode('finished')
      return
    }
    const delay = retryAt - Date.now()
    if (detail.status === 'RUNNING' && Number.isInteger(detail.logRevision) && delay <= 0) {
      subscribe()
    } else {
      onMode('polling')
      timer = setTimeout(poll, delay > 0 ? Math.min(delay, POLL_MS) : POLL_MS)
    }
  }

  function stop() {
    stopped = true
    disconnect()
  }

  return { start: poll, stop }
}
