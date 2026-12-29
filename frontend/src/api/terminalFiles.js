import axios from 'axios'
import { getToken } from '@/utils/auth'

function transferId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  return Array.from(bytes, (n, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + n.toString(16).padStart(2, '0')).join('')
}

export function createTerminalFileApi(key, token) {
  const client = axios.create({
    baseURL: '/api/terminal/files',
    headers: { 'X-Terminal-Session': key, ...(token ? { Authorization: 'Bearer ' + token } : {}) }
  })

  async function request(config) {
    if (getToken() !== token) throw new Error('登录状态已改变，请重新打开终端')
    try {
      const { data } = await client.request(config)
      return data
    } catch (error) {
      if (!error.response) throw error
      const { status, data } = error.response
      const text = data instanceof Blob ? await data.slice(0, 300).text() : data
      const message = typeof text === 'string' && !text.includes('<') ? text : data.message
      throw Object.assign(new Error(status === 413 ? '文件超过服务器上传限制' : message || '文件请求失败：' + status), { status })
    }
  }

  async function transfer(job, signal, progress) {
    const update = event => progress(event.loaded, event.rate)
    if (job.direction === 'download') {
      const blob = await request({
        url: '/download', params: { path: job.path }, signal,
        responseType: 'blob', onDownloadProgress: update
      })
      if (signal.aborted) return
      if (blob.size !== job.size) throw new Error('文件大小已改变，请刷新后重新下载')
      const link = document.createElement('a')
      link.href = URL.createObjectURL(blob)
      link.download = job.name
      link.click()
      setTimeout(() => URL.revokeObjectURL(link.href), 30000)
      return job.path
    }

    const id = transferId()
    function abort() {
      request({ method: 'delete', url: '/transfer', params: { transfer: id } })
        .catch(error => console.warn('取消远端传输失败:', error.message))
    }
    signal.addEventListener('abort', abort, { once: true })
    try {
      const { path } = await request({
        method: 'put', url: '', signal, data: job.file, onUploadProgress: update,
        headers: { 'Content-Type': 'application/octet-stream' },
        params: {
          transfer: id, directory: job.directory, name: job.name,
          policy: job.policy, size: job.size
        }
      })
      if (!path) throw new Error('服务器未确认上传结果')
      return path
    } finally {
      signal.removeEventListener('abort', abort)
    }
  }

  return {
    transfer,
    list: (path, signal) => request({ url: '', params: { path }, signal, timeout: 30000 })
  }
}
