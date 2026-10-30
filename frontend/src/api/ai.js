import request from './request'

/**
 * 站内 AI 问答（规则引擎）。
 * 参数设计对标盒马 AIAsk：question 必填；entry / productId / orderNo 为上下文；
 * sessionId / questionId 用于会话串联与埋点。
 */
export function aiAsk(data) {
  return request.post('/ai/ask', data, { silent: true })
}
