/**
 * WorkBuddy 账号登录回调分发。
 *
 * 规范（cloud-service 技能 auth/code-generation.md）：
 *  - 回调落在站点根路径（Relay 只回根），必须在路由守卫/页面挂载前处理，
 *    否则单次 code 会在守卫跳转中丢失。
 *  - 成功后只从 URL 清掉 code/state/provider 三个回调参数，保留业务参数（sharecode 等）。
 *  - 普通访问（无回调参数）不做任何 OAuth 处理，交由 getSession() 恢复会话。
 */
import { ElMessage } from 'element-plus'
import { cloud } from '@/config/cloud'

const RETURN_TO_KEY = 'cloud_backup_return_to'

export async function processCloudAuthCallback() {
  const url = new URL(location.href)
  if (!url.searchParams.has('code') && !url.searchParams.has('error')) return false

  const provider = url.searchParams.get('provider')
  if (provider !== 'workbuddy') return false // 本应用只接 WorkBuddy 回调

  const { data: session, error } = await cloud.auth.handleWorkBuddyCallback.call(cloud.auth)

  // 无论成败都不把回调参数留在地址栏，避免刷新重放已消费的 code
  for (const key of ['code', 'state', 'provider']) url.searchParams.delete(key)
  history.replaceState(null, '', `${url.pathname}${url.search}${url.hash}`)

  if (error) {
    ElMessage.error(`WorkBuddy 云端登录失败：${error.message || '授权交换异常'}`)
    return false
  }
  if (!session) return false // 空结果 = 普通返回，按未登录继续

  sessionStorage.setItem('cloud_backup_login_ok', '1')
  const returnTo = sessionStorage.getItem(RETURN_TO_KEY)
  if (returnTo) {
    sessionStorage.removeItem(RETURN_TO_KEY)
    // 登录前在管理端某页 → 回到该页（完整加载，让云登录态立即生效）
    location.replace(returnTo)
  }
  return true
}
