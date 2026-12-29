function shortcutKey(event) {
  if (event.type !== 'keydown' || event.defaultPrevented || event.isComposing ||
    event.altKey || event.shiftKey || !(event.ctrlKey || event.metaKey)) return ''
  return event.key.toLowerCase()
}

export function handleConsoleKeydown(event, content = event.currentTarget) {
  const view = event.currentTarget
  if (event.target !== view) return

  const key = shortcutKey(event)
  if (key === 'home' || key === 'end') {
    event.preventDefault()
    view.scrollTop = key === 'home' ? 0 : view.scrollHeight
    return
  }
  if (key === 'a') {
    event.preventDefault()
    if (content) view.ownerDocument.getSelection()?.selectAllChildren(content)
  }
}

export function attachTerminalShortcuts(term) {
  term.attachCustomKeyEventHandler(event => {
    const key = shortcutKey(event)
    if (key === 'a') {
      event.preventDefault()
      term.selectAll()
      return false
    }
    // 保留浏览器的 copy/paste 事件交给 xterm，无选区时仍向 PTY 发送 Ctrl+C。
    if (key === 'v' || (key === 'c' && term.hasSelection())) return false
    if ((key === 'home' || key === 'end') && term.options.disableStdin) {
      event.preventDefault()
      if (key === 'home') term.scrollToTop()
      else term.scrollToBottom()
      return false
    }
    return true
  })
}
