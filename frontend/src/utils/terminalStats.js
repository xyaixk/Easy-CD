import { isHostInEnvironment } from './hostTerminal.js'

export function findTerminalHost(tab, hosts) {
  return hosts.find(host => isHostInEnvironment(host, tab.environmentId) &&
    String(host.id) === String(tab.target.host.id))
}

function size(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return '—'
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB']
  let index = 0
  while (bytes >= 1024 && index < units.length - 1) {
    bytes /= 1024
    index++
  }
  return `${Number(bytes.toFixed(2))} ${units[index]}`
}

function usage(used, total) {
  return total > 0 ? `${size(used)} / ${size(total)}` : size(used)
}

function metric(label, percent, hint) {
  return {
    label, hint,
    value: Number.isFinite(percent) ? `${Number(percent.toFixed(1))}%` : '—'
  }
}

export function terminalMetrics(target, sample) {
  const data = sample ?? {}
  const cpu = metric('CPU', data.cpuPercent, data.cpuCores ? `${data.cpuCores} 核` : '')
  return target.host
    ? [
        cpu,
        metric('内存', data.memPercent, usage(data.memUsed, data.memTotal)),
        metric('磁盘', data.diskPercent, usage(data.diskUsed, data.diskTotal))
      ]
    : [cpu, metric('内存', data.memPercent, usage(data.memoryUsage, data.memoryLimit))]
}
