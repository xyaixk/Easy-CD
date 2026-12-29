import test from 'node:test'
import assert from 'node:assert/strict'
import { attachTerminalShortcuts, handleConsoleKeydown } from './consoleShortcuts.js'
import { copyLogSelection } from './logConsole.js'

function keydown(key, modifiers = {}) {
  return {
    type: 'keydown', key, ctrlKey: true, defaultPrevented: false, ...modifiers,
    preventDefault() { this.defaultPrevented = true }
  }
}

function terminal() {
  return {
    selected: false,
    attachCustomKeyEventHandler(handler) { this.handle = handler },
    selectAll() { this.selected = true },
    hasSelection() { return this.selected }
  }
}

test('终端全选不发送控制字符，复制保留浏览器 copy 事件，无选区时仍可中断命令', () => {
  const term = terminal()
  attachTerminalShortcuts(term)
  assert.equal(term.handle(keydown('c')), true)
  const all = keydown('a')
  assert.equal(term.handle(all), false)
  assert.equal(all.defaultPrevented, true)
  assert.equal(term.selected, true)
  const copy = keydown('c')
  assert.equal(term.handle(copy), false)
  assert.equal(copy.defaultPrevented, false)
})

test('终端支持 Cmd，忽略输入法、其他组合键和非 keydown 事件', () => {
  const term = terminal()
  attachTerminalShortcuts(term)
  for (const modifiers of [{ ctrlKey: false }, { altKey: true }, { shiftKey: true },
    { isComposing: true }, { defaultPrevented: true }, { type: 'keyup' }]) {
    assert.equal(term.handle(keydown('a', modifiers)), true)
  }
  assert.equal(term.selected, false)
  const cmd = { ctrlKey: false, metaKey: true }
  assert.equal(term.handle(keydown('A', cmd)), false)
  assert.equal(term.handle(keydown('c', cmd)), false)
  assert.equal(term.handle(keydown('x')), true)
})

test('Ctrl+V 和 Cmd+V 交给浏览器触发 xterm 原生粘贴，不向终端发送控制字符', () => {
  const term = terminal()
  attachTerminalShortcuts(term)
  for (const modifiers of [{}, { ctrlKey: false, metaKey: true }]) {
    const paste = keydown('v', modifiers)
    assert.equal(term.handle(paste), false)
    assert.equal(paste.defaultPrevented, false)
  }
})

test('文本控制台只全选当前区域，保留原生复制及输入框快捷键', () => {
  let selected
  const selection = { selectAllChildren(node) { selected = node } }
  const view = { ownerDocument: { getSelection: () => selection } }
  const all = keydown('a', { currentTarget: view, target: view })
  handleConsoleKeydown(all)
  assert.equal(all.defaultPrevented, true)
  assert.equal(selected, view)
  const copy = keydown('c', { currentTarget: view, target: view })
  handleConsoleKeydown(copy)
  assert.equal(copy.defaultPrevented, false)
  const input = keydown('a', { currentTarget: view, target: { tagName: 'INPUT' } })
  handleConsoleKeydown(input)
  assert.equal(input.defaultPrevented, false)
})

test('Ctrl+Home/End 在日志中滚动，在交互终端中保留原有键位', () => {
  const view = { scrollHeight: 500 }
  const term = terminal()
  term.scrollToTop = () => { term.top = 0 }
  term.scrollToBottom = () => { term.top = 500 }
  attachTerminalShortcuts(term)
  for (const [key, expected] of [['End', 500], ['Home', 0]]) {
    handleConsoleKeydown(keydown(key, { target: view, currentTarget: view }))
    assert.equal(view.scrollTop, expected)
    term.options = { disableStdin: false }
    assert.equal(term.handle(keydown(key)), true)
    term.options = { disableStdin: true }
    assert.equal(term.handle(keydown(key)), false)
    assert.equal(term.top, expected)
  }
})

test('日志全选复制全部已加载行，局部选区不覆盖原生复制', () => {
  const selection = {
    selectAllChildren(node) { this.anchorNode = this.focusNode = node }
  }
  const view = { ownerDocument: { getSelection: () => selection } }
  const container = { ownerDocument: view.ownerDocument }
  const logs = Array.from({ length: 501 }, (_, index) => ({
    level: 'INFO', service: 'api', thread: 'main', logger: 'web', message: `line ${index}`
  }))
  const event = {
    clipboardData: { setData(type, text) { this[type] = text } },
    preventDefault() { this.defaultPrevented = true }
  }
  copyLogSelection(event, view, logs)
  assert.ok(!event.defaultPrevented)
  handleConsoleKeydown(keydown('a', { currentTarget: container, target: container }), view)
  copyLogSelection(event, view, logs)
  assert.ok(event.defaultPrevented)
  const lines = event.clipboardData['text/plain'].split('\n')
  assert.equal(lines.length, 501)
  assert.match(lines[0], /api \[main\] web \(-\) line 0$/)
  assert.match(lines.at(-1), /line 500$/)
})
