/**
 * WorkBuddy 云服务配置与客户端（全应用唯一实例）。
 *
 * publicConfig 三个值来自 workbuddy_cloud_service activate 返回的 publicConfig：
 *  - endpoint          数据面基址（随发布域走，勿手改为其他域名）
 *  - oauthRelayBaseUrl OAuth Relay 基址（WorkBuddy 账号登录必传）
 *  - publishableKey    应用标识（无权限含义，服务端按 Origin 精确校验；不入日志）
 * 初始化规范见 cloud-service 技能 SKILL.md「How an App Talks to It」。
 */
import { createWorkBuddyCloud } from '@tencent-ai/workbuddy-cloud-sdk'

export const publicConfig = {
  endpoint: 'https://xianda-fresh-37800.app.workbuddy.host',
  oauthRelayBaseUrl: 'https://www.workbuddy.cn/v2/as/genie-baas/oauth',
  publishableKey: 'wbpk_ArTgh65Dp2gPO7e1N0iYRU_56cS9r0E5qa0cZVCfwRcS376a1MV47u7',
}

export const cloud = createWorkBuddyCloud({
  endpoint: publicConfig.endpoint,
  oauthRelayBaseUrl: publicConfig.oauthRelayBaseUrl,
  publishableKey: publicConfig.publishableKey,
})
