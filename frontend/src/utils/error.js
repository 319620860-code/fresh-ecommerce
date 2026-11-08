/**
 * 统一错误文案：把 HTTP / 网络 / 业务错误翻译成人话。
 * 页面只展示 humanError(e) 的返回值；原始信息用 errorDetail(e) 放进 tooltip 或控制台。
 */

const HTTP_TEXT = {
  400: '请求参数不正确，请检查后重试',
  401: '登录已过期，请重新登录',
  403: '没有权限执行该操作',
  404: '请求的内容不存在或已下线',
  405: '当前操作不被支持',
  408: '请求超时，请稍后重试',
  409: '数据已被其他操作修改，请刷新后重试',
  422: '提交的内容不符合要求，请检查后重试',
  429: '操作太频繁，请稍后再试',
  500: '服务暂时不可用，请稍后重试',
  502: '服务暂时不可用，请稍后重试',
  503: '服务正在维护，请稍后重试',
  504: '服务响应超时，请稍后重试'
}

let seq = 0
function logRef() {
  seq = (seq + 1) % 1000
  return `ERR-${Date.now().toString(36).toUpperCase()}${String(seq).padStart(3, '0')}`
}

function rawMessage(e) {
  return e?.response?.data?.message || e?.response?.data?.msg || ''
}

/** 后端业务码（HTTP 200 也可能是业务失败，由拦截器抛错时带上） */
function businessCode(e) {
  return e?.response?.data?.code ?? e?.code
}

/** 是否像「code=500」「Request failed with status code 500」这类不适合直出的原文 */
function looksTechnical(text) {
  return /code\s*=\s*\d+|status code \d+|ECONN|ERR_|timeout of \d+ms|Network Error/i.test(String(text || ''))
}

/**
 * 错误分类：页面据此区分「请求失败 / 真的没有数据 / 无权限」。
 * 后端业务错误是 HTTP 200 + {code!=200}，由 request.js 标记 business=true，
 * 不能仅凭「没有 response」就当成网络错误。
 * @returns {'offline'|'timeout'|'network'|'unauthorized'|'forbidden'|'notfound'|'server'|'business'|'http'|'unknown'}
 */
export function errorKind(e) {
  if (!e) return 'unknown'
  if (e.business) {
    const code = Number(e.businessCode ?? e.code)
    if (code === 401) return 'unauthorized'
    if (code === 403) return 'forbidden'
    if (code === 404) return 'notfound'
    return 'business'
  }
  if (!e.response) {
    if (typeof navigator !== 'undefined' && navigator.onLine === false) return 'offline'
    if (e.code === 'ECONNABORTED' || /timeout/i.test(e.message || '')) return 'timeout'
    return 'network'
  }
  const status = Number(e.response.status)
  if (status === 401) return 'unauthorized'
  if (status === 403) return 'forbidden'
  if (status === 404) return 'notfound'
  if (status >= 500) return 'server'
  return 'http'
}

/**
 * @param {*} e 捕获到的异常
 * @param {string} fallback 无法判断时的兜底文案（默认「操作失败，请稍后重试」）
 * @returns {string} 可直接展示给管理员的中文错误
 */
export function humanError(e, fallback = '操作失败，请稍后重试') {
  if (!e) return fallback

  // 业务错误（HTTP 200 + code!=200）：保留后端中文文案；404 明确表达「不存在」
  if (e.business) {
    const message = String(e.bizMessage || e.message || '').trim()
    if (message && !looksTechnical(message)) return message
    const code = Number(e.businessCode ?? e.code)
    if (HTTP_TEXT[code]) return HTTP_TEXT[code]
    return fallback
  }

  // 网络层：没有响应
  if (!e.response) {
    if (typeof navigator !== 'undefined' && navigator.onLine === false) {
      return '网络已断开，请检查连接后重试'
    }
    if (e.code === 'ECONNABORTED' || /timeout/i.test(e.message || '')) {
      return '请求超时，请检查网络后重试'
    }
    return `网络异常，请检查连接后重试（日志编号 ${logRef()}）`
  }

  const status = Number(e.response.status)
  const message = String(rawMessage(e) || '').trim()
  const code = businessCode(e)

  // 明确的 HTTP 状态优先
  if (HTTP_TEXT[status]) {
    // 后端给了可读中文就原样透传（429 限流文案等），没有才回落到前端固定表
    if (message && !looksTechnical(message)) return message
    if (status >= 500) return `${HTTP_TEXT[status]}（日志编号 ${logRef()}）`
    return HTTP_TEXT[status]
  }

  // 业务错误：保留后端中文 message
  if (message && !looksTechnical(message)) return message

  if (code === 401) return HTTP_TEXT[401]
  if (code === 403) return HTTP_TEXT[403]
  if (code === 404) return HTTP_TEXT[404]

  return fallback
}

/** 原始错误详情：用于折叠展示 / console，不直接作为主文案 */
export function errorDetail(e) {
  if (!e) return ''
  const status = e.response?.status
  const data = e.response?.data
  const parts = []
  if (status) parts.push(`HTTP ${status}`)
  if (data?.code != null) parts.push(`code=${data.code}`)
  if (data?.message) parts.push(data.message)
  if (!status && e.message) parts.push(e.message)
  return parts.join(' · ')
}
