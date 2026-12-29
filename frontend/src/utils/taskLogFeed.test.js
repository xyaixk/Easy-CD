import test from 'node:test'
import assert from 'node:assert/strict'
import { createTaskLogFeed } from './taskLogFeed.js'

function fixture(t, responses) {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] })
  const sockets = []
  const states = []
  const details = []
  const errors = []
  let calls = 0
  const feed = createTaskLogFeed({
    read: async () => {
      const value = responses[Math.min(calls++, responses.length - 1)]
      if (value instanceof Error) throw value
      return { id: 41, status: 'RUNNING', commandLog: '初始', logRevision: 0, ...value }
    },
    connect: () => {
      const socket = { close() { this.closed = true }, send(data) { this.request = JSON.parse(data) } }
      sockets.push(socket)
      return socket
    },
    token: () => 'session',
    onDetail: data => details.push(data),
    onMode: mode => states.push(mode),
    onError: error => errors.push(error)
  })
  t.after(feed.stop)
  const advance = async ms => {
    t.mock.timers.tick(ms)
    await Promise.resolve()
    await Promise.resolve()
  }
  return { feed, sockets, states, details, errors, advance, calls: () => calls }
}

function frame(socket, fields) {
  socket.onmessage({ data: JSON.stringify({ revision: 0, offset: 2, reset: false, text: '🚀', more: false, ...fields }) })
}

test('历史快照衔接实时增量，回卷覆盖，终态回查后停止', async t => {
  const f = fixture(t, [{}, { status: 'SUCCESS', commandLog: '最终' }])
  await f.feed.start()
  const ws = f.sockets[0]
  ws.onopen()
  assert.deepEqual(ws.request, { taskId: 41, token: 'session', offset: 2, revision: 0 })
  frame(ws, {})
  assert.equal(f.details.at(-1).commandLog, '初始🚀')
  frame(ws, { offset: 4, text: '完成' })
  assert.equal(f.details.at(-1).commandLog, '初始🚀完成')
  await f.advance(15000)
  assert.equal(f.calls(), 1)
  frame(ws, { revision: 1, offset: 0, reset: true, text: '新快照' })
  assert.equal(f.details.at(-1).commandLog, '新快照')
  ws.onmessage({ data: '{"type":"sync"}' })
  await f.advance(0)
  assert.equal(f.details.at(-1).status, 'SUCCESS')
  assert.equal(f.details.at(-1).commandLog, '最终')
  assert.ok(ws.closed)
  await f.advance(60000)
  assert.equal(f.calls(), 2)
})

test('日志断档自动回查并按新偏移重连，关闭后忽略旧连接消息', async t => {
  const f = fixture(t, [{}, { commandLog: '补齐日志' }])
  await f.feed.start()
  const ws = f.sockets[0]
  ws.onopen()
  const stale = ws.onmessage
  frame(ws, { offset: 8 })
  assert.ok(ws.closed)
  await f.advance(0)
  assert.equal(f.details.at(-1).commandLog, '补齐日志')
  assert.equal(f.states.at(-1), 'polling')
  await f.advance(1000)
  const next = f.sockets[1]
  next.onopen()
  assert.equal(next.request.offset, 4)
  frame(next, { offset: 4, text: '新' })
  stale({ data: '{"type":"sync"}' })
  assert.equal(f.details.at(-1).commandLog, '补齐日志新')
  f.feed.stop()
  assert.ok(next.closed)
  await f.advance(60000)
  assert.equal(f.sockets.length, 2)
})

test('排队及无本机流时保持轮询，短暂的 HTTP 故障自动恢复', async t => {
  const f = fixture(t, [{ status: 'PENDING' }, new Error('offline'), { logRevision: null }, { status: 'FAILED' }])
  await f.feed.start()
  await f.advance(2000)
  assert.equal(f.errors.at(-1), 'offline')
  await f.advance(2000)
  await f.advance(2000)
  assert.equal(f.sockets.length, 0)
  assert.equal(f.details.at(-1).status, 'FAILED')
})

test('连接超时和心跳中断均回退到 HTTP', async t => {
  const f = fixture(t, [{}])
  await f.feed.start()
  await f.advance(6000)
  assert.ok(f.sockets[0].closed)
  await f.advance(1000)
  const ws = f.sockets[1]
  ws.onopen()
  frame(ws, {})
  await f.advance(19000)
  ws.onmessage({ data: '{"type":"heartbeat"}' })
  await f.advance(30000)
  assert.equal(f.states.at(-1), 'live')
  await f.advance(16000)
  assert.ok(ws.closed)
  assert.equal(f.states.at(-1), 'polling')
})

test('已结束任务不连接且关闭时的在途响应不再渲染', async t => {
  const f = fixture(t, [{ status: 'FAILED' }])
  const request = f.feed.start()
  f.feed.stop()
  await request
  assert.equal(f.details.length, 0)
  assert.equal(f.sockets.length, 0)
})

test('握手被拒绝不重复下载刚获取的日志，退避期间每两秒继续轮询', async t => {
  const f = fixture(t, [{}])
  await f.feed.start()
  f.sockets[0].onerror()
  assert.equal(f.calls(), 1)
  await f.advance(1000)
  assert.equal(f.calls(), 2)
  f.sockets[1].onclose()
  await f.advance(2000)
  assert.equal(f.calls(), 3)
  f.sockets[2].onerror()
  await f.advance(2000)
  assert.equal(f.calls(), 4)
  assert.equal(f.sockets.length, 3)
  await f.advance(2000)
  assert.equal(f.calls(), 5)
  assert.equal(f.sockets.length, 4)
})
