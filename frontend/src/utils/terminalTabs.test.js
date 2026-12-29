import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { useTerminalTabs } from '../composables/useTerminalTabs.js'
import { findTerminalHost, terminalMetrics } from './terminalStats.js'

const host = { id: 7, hostname: 'node', ip: '192.0.2.7', environmentId: 1 }
const replica = { id: 'task-1', name: 'order.1', status: 'running', containerId: 'abc' }

test('终端统计只匹配会话原环境的同一主机，不回退到开窗时的快照', () => {
  const tab = { environmentId: 1, target: { host } }
  const other = [{ ...host, environmentId: 2 }, { ...host, id: 8 }]
  const latest = { ...host, id: '7', environmentId: '1', cpuPercent: 12.5 }
  assert.equal(findTerminalHost(tab, other), undefined)
  assert.equal(findTerminalHost(tab, [...other, latest]), latest)
})

test('主机概览区分零值和空采样，只有主机展示根分区', () => {
  const rows = terminalMetrics({ host }, { cpuPercent: 0, memPercent: null, diskPercent: 48.03 })
  assert.deepEqual(rows.map(row => row.value), ['0%', '—', '48%'])
  assert.deepEqual(terminalMetrics({ host }, null).map(row => row.value), ['—', '—', '—'])
})

test('容器使用副本内存限额，不展示主机磁盘，不截断多核 CPU', () => {
  const rows = terminalMetrics({ replica }, {
    cpuPercent: 158.3, memPercent: 25, memoryUsage: 256 * 1024 ** 2, memoryLimit: 1024 ** 3, diskPercent: 99
  })
  assert.deepEqual(rows.map(row => row.value), ['158.3%', '25%'])
  assert.equal(rows[1].hint, '256 MiB / 1 GiB')
})

test('连续打开相同主机复用正在连接的页签，主动新建后独立维护状态', () => {
  const dock = useTerminalTabs(ref(1))
  dock.open({ host })
  const first = dock.active.value
  dock.open({ host: { ...host, id: '7' } })
  assert.equal(dock.tabs.value.length, 1)
  dock.open({ host }, true)
  const second = dock.active.value
  assert.notEqual(second.id, first.id)
  assert.equal(second.number, 2)
  dock.setStatus(first.id, 'connected')
  dock.setStatus(second.id, 'closed')
  dock.open({ host })
  assert.equal(dock.active.value.id, first.id)
  assert.equal(dock.active.value.status, 'connected')
  assert.equal(dock.tabs.value[1].status, 'closed')
})

test('容器以服务和副本区分，和主机互不影响，关闭后按相邻页签切换', () => {
  const dock = useTerminalTabs(ref(1))
  dock.open({ host })
  const first = dock.active.value
  dock.open({ serviceId: 7, replica })
  const second = dock.active.value
  dock.open({ serviceId: 8, replica })
  const third = dock.active.value
  dock.open({ serviceId: '7', replica })
  assert.equal(dock.tabs.value.length, 3)
  assert.equal(dock.active.value.id, second.id)
  dock.close(second.id)
  assert.equal(dock.active.value.id, third.id)
  dock.close(first.id)
  assert.equal(dock.active.value.id, third.id)
  dock.close(third.id)
  assert.equal(dock.active.value, null)
  assert.equal(dock.expanded.value, false)
})

test('收起不销毁会话，切换后重新展开，重连仅更新选中页签', () => {
  const dock = useTerminalTabs(ref(1))
  dock.open({ host })
  const first = dock.active.value
  dock.setStatus(first.id, 'closed')
  dock.open({ serviceId: 7, replica })
  const second = dock.active.value
  dock.expanded.value = false
  assert.equal(dock.tabs.value.length, 2)
  dock.select(first.id)
  assert.equal(dock.expanded.value, true)
  dock.reconnect(first.id)
  assert.equal(dock.active.value.id, first.id)
  assert.equal(dock.active.value.status, 'connecting')
  assert.equal(dock.active.value.revision, 1)
  assert.equal(dock.tabs.value[1], second)
  dock.reconnect(first.id)
  assert.equal(dock.active.value.revision, 1)
})

test('部署任务锁定时清理对应服务的所有会话，不影响其余服务和 SSH', () => {
  const dock = useTerminalTabs(ref(1))
  dock.open({ host })
  dock.open({ serviceId: 8, replica })
  dock.open({ serviceId: 7, replica })
  dock.open({ serviceId: 7, replica }, true)
  dock.closeBlocked(new Map([['7', {}]]))
  assert.equal(dock.tabs.value.length, 2)
  assert.equal(dock.active.value.target.serviceId, 8)
  assert.equal(dock.tabs.value[0].target.host.id, host.id)
})

test('切换环境保留收起的会话，同名同 ID 的主机和容器按环境复用', () => {
  const env = ref(1)
  const dock = useTerminalTabs(env)
  const container = { serviceId: 7, replica }
  dock.open({ host })
  const sshId = dock.active.value.id
  dock.setStatus(sshId, 'connected')
  dock.open(container)
  const first = dock.active.value
  dock.expanded.value = false

  env.value = 2
  assert.equal(dock.active.value, first)
  assert.equal(dock.expanded.value, false)
  assert.equal(dock.findTab({ host }), undefined)
  dock.open({ host: { ...host, environmentId: 2 } })
  dock.open(container)
  assert.deepEqual(dock.tabs.value.map(tab => tab.environmentId), [1, 1, 2, 2])
  assert.equal(dock.active.value.number, 1)

  dock.closeBlocked(new Map([['7', {}]]))
  assert.deepEqual(dock.tabs.value.map(tab => tab.environmentId), [1, 1, 2])
  env.value = '1'
  dock.open(container)
  assert.equal(dock.active.value, first)
  dock.open({ host })
  assert.equal(dock.active.value.id, sshId)
  assert.equal(dock.active.value.status, 'connected')
  assert.equal(dock.active.value.revision, 0)
})

test('跨环境重连或复制页签沿用原连接的环境', () => {
  const env = ref(1)
  const dock = useTerminalTabs(env)
  dock.open({ serviceId: 7, replica })
  const tab = dock.active.value
  env.value = 2
  dock.setStatus(tab.id, 'closed')
  dock.reconnect(tab.id)
  assert.equal(dock.active.value.environmentId, 1)
  dock.open(tab.target, true, tab.environmentId)
  assert.equal(dock.active.value.environmentId, 1)
  assert.equal(dock.active.value.number, 2)
  assert.equal(dock.findTab(tab.target), undefined)
})
