// 手机号脱敏：保留前 3 后 4，中间以 **** 替代；长度不足 7 位原样返回。
// 与 Java common/PrivacyMask.maskPhone、镜像 lib/util.js maskPhone 逐字同口径。
// 用于所有面向用户的手机号展示场景（地址、订单、账号等），
// 输入框与验证码发送逻辑不调用本函数（需完整号码）。
export function maskPhone(p) {
  if (!p || typeof p !== 'string') return p
  return p.length < 7 ? p : p.slice(0, 3) + '****' + p.slice(-4)
}
