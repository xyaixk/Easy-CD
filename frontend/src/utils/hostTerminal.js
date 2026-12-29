export function isHostInEnvironment(host, environmentId) {
  return environmentId != null && host?.environmentId != null &&
    String(host.environmentId) === String(environmentId)
}

// 每个 UTF-16 单元最多编码为 3 字节，连同输入前缀留在 64 KiB 以内。
const INPUT_CHUNK_SIZE = 16 * 1024

export function sendHostInput(socket, data) {
  let start = 0
  while (start < data.length) {
    let end = Math.min(start + INPUT_CHUNK_SIZE, data.length)
    const last = data.charCodeAt(end - 1)
    if (end < data.length && last >= 0xd800 && last <= 0xdbff) end--
    socket.send('0' + data.slice(start, end))
    start = end
  }
}
