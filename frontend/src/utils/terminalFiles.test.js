import test from 'node:test'
import assert from 'node:assert/strict'
import { createTransferQueue, droppedFiles, oscDirectory, joinPath } from './terminalFiles.js'

const flush = () => new Promise(resolve => setImmediate(resolve))
const items = ['a', 'b', 'c'].map(name => ({ file: { size: 10 }, name }))

test('目录提示只接受 file URI，上传保留多层相对路径', () => {
  assert.equal(oscDirectory('file://node/opt/%E5%BA%94%E7%94%A8'), '/opt/应用')
  assert.equal(oscDirectory('file://node/tmp/%00'), '')
  assert.equal(oscDirectory('https://host/tmp'), '')
  assert.equal(oscDirectory('file:///invalid%'), '')
  assert.equal(joinPath('/', 'a/b'), '/a/b')
  assert.throws(() => joinPath('/opt', 'a/../b'))
  assert.throws(() => joinPath('/opt', '/etc'))
})

test('递归拖入目录读取所有批次', async () => {
  const batches = [[{ name: '1', isFile: true, file: cb => cb(1) }], [{ name: '2', isFile: true, file: cb => cb(2) }], []]
  const folder = { name: 'dir', isDirectory: true, createReader: () => ({ readEntries: cb => cb(batches.shift()) }) }
  const result = await droppedFiles({ items: [{ kind: 'file', webkitGetAsEntry: () => folder }] })
  assert.deepEqual(result, [{ name: 'dir/1', file: 1 }, { name: 'dir/2', file: 2 }])
})

test('并发上限为 2，完成后继续排队；取消全部不会启动剩余任务', async () => {
  const pending = []
  const q = createTransferQueue((job, signal, progress) => new Promise(resolve => {
    progress(5, 10)
    pending.push({ job, resolve, signal })
  }))
  q.upload(items, '/first')
  q.upload(items, '/other')
  assert.equal(pending.length, 2)
  assert.equal(q.percent.value, 17)
  pending[0].resolve()
  await flush()
  assert.equal(pending.length, 3)
  assert.equal(pending[2].job.directory, '/first')
  q.cancelAll()
  assert.ok(pending[1].signal.aborted)
  pending[1].resolve()
  pending[2].resolve()
  await flush()
  assert.equal(pending.length, 3)
  assert.deepEqual(q.jobs.value.map(x => x.state), ['done', ...Array(5).fill('cancelled')])
})

test('同名处理只作用于本批次；失败重试保留原路径', async () => {
  let fail = true
  const q = createTransferQueue(async job => {
    if (job.policy === 'ask') throw Object.assign(new Error('已存在'), { status: 409 })
    if (fail) throw new Error('断开')
    return '/a/renamed'
  })
  q.upload(items, '/a')
  q.upload(items.slice(0, 1), '/b')
  await flush()
  q.resolveConflict('rename', true)
  await flush()
  assert.equal(q.jobs.value[0].state, 'failed')
  assert.equal(q.conflict.value.directory, '/b')
  q.resolveConflict('skip', true)
  fail = false
  q.retry(q.jobs.value[0])
  await flush()
  assert.equal(q.jobs.value[0].state, 'done')
  assert.equal(q.jobs.value[0].saved, '/a/renamed')
  assert.equal(q.jobs.value[3].state, 'skipped')
})

test('已列出的同名文件先确认再发送，零字节文件也能完成', async () => {
  const sent = []
  const q = createTransferQueue(async job => { sent.push(job.policy); return job.path })
  q.upload([{ name: 'empty', file: { size: 0 } }], '/app', new Set(['empty']))
  await flush()
  assert.deepEqual(sent, [])
  assert.equal(q.conflict.value.path, '/app/empty')
  q.resolveConflict('overwrite', false)
  await flush()
  assert.deepEqual(sent, ['overwrite'])
  assert.equal(q.percent.value, 100)
})
