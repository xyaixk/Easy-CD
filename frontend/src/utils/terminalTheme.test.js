import test from 'node:test'
import assert from 'node:assert/strict'
import { createTerminalTheme } from './terminalTheme.js'

test('不同环境拥有独立的页签、终端背景、光标和选区颜色', () => {
  const dev = createTerminalTheme('#10B981')
  const prod = createTerminalTheme('#ef4444')
  assert.equal(dev.style['--env-color'], '#10b981')
  assert.equal(prod.style['--env-color'], '#ef4444')
  assert.equal(dev.style['--terminal-bg'], dev.xterm.background)
  assert.equal(prod.xterm.cursorAccent, prod.xterm.background)
  for (const key of ['background', 'cursor', 'selectionBackground', 'scrollbarSliderBackground']) {
    assert.notEqual(dev.xterm[key], prod.xterm[key])
  }
  assert.equal(dev.xterm.foreground, prod.xterm.foreground)
})

test('缺失或无效环境色回退至平台默认色，支持短十六进制颜色', () => {
  const fallback = createTerminalTheme('#667eea')
  for (const color of [null, undefined, '', 'invalid', '#xyz', 42]) {
    assert.deepEqual(createTerminalTheme(color), fallback)
  }
  assert.deepEqual(createTerminalTheme('#abc'), createTerminalTheme('#aabbcc'))
})

test('极端环境色仍保留深色背景与清晰光标，不覆盖终端 ANSI 颜色', () => {
  for (const color of ['#fff', '#000', '#ff0', '#00f']) {
    const { xterm } = createTerminalTheme(color)
    const channels = value => value.slice(1).match(/../g).map(hex => parseInt(hex, 16))
    assert.ok(Math.max(...channels(xterm.background)) < 60)
    assert.ok(Math.min(...channels(xterm.cursor)) >= 145)
    assert.equal(xterm.red, undefined)
    assert.equal(xterm.green, undefined)
  }
})
