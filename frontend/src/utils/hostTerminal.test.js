import test from 'node:test'
import assert from 'node:assert/strict'
import { isHostInEnvironment, sendHostInput } from './hostTerminal.js'

test('旧环境卡片或缺失环境信息的卡片不能打开终端', () => {
  const host = { id: 7, environmentId: 1 }
  assert.equal(isHostInEnvironment(host, 2), false)
  assert.equal(isHostInEnvironment(host, null), false)
  assert.equal(isHostInEnvironment({ id: 7 }, 1), false)
  assert.equal(isHostInEnvironment({ id: 7 }, null), false)
  assert.equal(isHostInEnvironment(host, '1'), true)
})

test('普通按键单帧发送，空输入不发送', () => {
  const frames = []
  const socket = { send: frame => frames.push(frame) }
  sendHostInput(socket, '')
  sendHostInput(socket, '\x1b[A')
  assert.deepEqual(frames, ['0\x1b[A'])
})

test('大段粘贴逐帧带输入前缀，按 UTF-8 传输后仍能完整还原', () => {
  for (const text of ['a'.repeat(65536), '配置'.repeat(30000),
    'x'.repeat(16383) + '😀'.repeat(30000) + '\r\n结束']) {
    const frames = []
    sendHostInput({ send: frame => frames.push(frame) }, text)
    assert.ok(frames.length > 1)
    for (const frame of frames) {
      assert.equal(frame[0], '0')
      assert.ok(frame.length > 1 && Buffer.byteLength(frame) <= 64 * 1024)
    }
    assert.equal(frames.map(frame => Buffer.from(frame.slice(1)).toString()).join(''), text)
  }
})
