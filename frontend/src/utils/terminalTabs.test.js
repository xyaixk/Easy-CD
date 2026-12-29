import test from 'node:test'
import assert from 'node:assert/strict'
import { useTerminalTabs } from '../composables/useTerminalTabs.js'

const host = { id: 7, hostname: 'node', ip: '192.0.2.7', environmentId: 1 }
const replica = { id: 'task-1', name: 'order.1', status: 'running', containerId: 'abc' }

test('连续打开相同主机复用正在连接的页签，主动新建后独立维护状态', () => {
  const dock = useTerminalTabs()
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
  const dock = useTerminalTabs()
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
  const dock = useTerminalTabs()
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
  const dock = useTerminalTabs()
  dock.open({ host })
  dock.open({ serviceId: 8, replica })
  dock.open({ serviceId: 7, replica })
  dock.open({ serviceId: 7, replica }, true)
  dock.closeBlocked(new Map([['7', {}]]))
  assert.equal(dock.tabs.value.length, 2)
  assert.equal(dock.active.value.target.serviceId, 8)
  assert.equal(dock.tabs.value[0].target.host.id, host.id)
})
