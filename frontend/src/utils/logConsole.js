export function formatTime(iso) {
  if (!iso) return ''
  const d = new Date(iso)
  const pad = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

export const shortTrace = t => t ? t.slice(0, 8) + '…' : '-'

function formatLogLine(row) {
  return [
    formatTime(row.timestamp), (row.level || '').padEnd(5, ' '), row.service,
    `[${row.thread ?? ''}]`, row.logger, `(${shortTrace(row.traceId)})`, row.bizMessage || row.message
  ].join(' ')
}

export function copyLogSelection(event, view, logs) {
  if (!event.clipboardData || !view) return
  const selection = view.ownerDocument.getSelection()
  if (!selection || selection.isCollapsed || selection.anchorNode !== view || selection.focusNode !== view) return

  // 虚拟列表只渲染可见行，全选复制需要包含全部已加载日志。
  event.clipboardData.setData('text/plain', logs.map(formatLogLine).join('\n'))
  event.preventDefault()
}
