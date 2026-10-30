import request from './request'

/** 邀请有礼：我的邀请码与邀请战绩 */
export function memberInvite() {
  return request.get('/invite/my')
}
