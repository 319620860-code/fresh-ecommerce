import request from './request'

/** 用户注册 */
export function register(data) {
  return request.post('/auth/register', data)
}

/** 用户登录，返回 { token, user } */
export function login(data) {
  return request.post('/auth/login', data)
}

/** 当前登录用户信息 */
export function profile() {
  return request.get('/auth/profile')
}

/** 退出登录：通知服务端吊销当前令牌（加入黑名单），此后旧 token 立即失效 */
export function logout() {
  return request.post('/auth/logout')
}

/** 短信通道策略（mock / cloud；真实模式需图形码） */
export function smsConfig() {
  return request.get('/auth/sms/config')
}

/** 发送验证码（演示模式返回 code） */
export function smsSend(data) {
  return request.post('/auth/sms/send', data)
}

/** 获取图形验证码（返回 { key, image }，image 为可直接用于 <img src> 的 data URI） */
export function fetchCaptcha() {
  return request.get('/auth/captcha')
}

/** 验证码登录（多账号同号时返回 needSelect + candidates） */
export function smsLogin(data) {
  return request.post('/auth/sms/login', data)
}

/** 验证码登录确认（多账号同号时选定账号） */
export function smsLoginConfirm(data) {
  return request.post('/auth/sms/login/confirm', data)
}

/** 验证码找回密码 */
export function smsReset(data) {
  return request.post('/auth/sms/reset', data)
}

/** 验证码找回密码确认 */
export function smsResetConfirm(data) {
  return request.post('/auth/sms/reset/confirm', data)
}

/** 修改密码（登录态，验证码） */
export function smsChange(data) {
  return request.post('/auth/sms/change', data)
}

/** 绑定/更换手机号（登录态，验证码发到新手机号） */
export function bindPhone(data) {
  return request.post('/auth/phone/bind', data)
}

/** 邮箱通道策略（是否启用 / 是否需要图形码） */
export function emailConfig() {
  return request.get('/auth/email/config')
}

/** 发送邮箱验证码（收件人支持任意邮箱域；真实模式不返回验证码） */
export function emailSend(data) {
  return request.post('/auth/email/send', data)
}

/** 邮箱验证码登录（未注册邮箱验证通过后自动注册） */
export function emailLogin(data) {
  return request.post('/auth/email/login', data)
}

/** 绑定/更换邮箱（登录态，验证码发到待绑定邮箱） */
export function bindEmail(data) {
  return request.post('/auth/email/bind', data)
}

/** 注销账号（P3-4，个保法删除权；需密码二次确认） */
export function deactivateAccount(data) {
  return request.post('/auth/deactivate', data)
}
