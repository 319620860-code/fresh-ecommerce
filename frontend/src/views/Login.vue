<template>
  <div class="login-page">
    <!-- 居中卡片：左白品牌区 + 右品牌色登录区（参考后台工作台排版） -->
    <!-- 移动端背景装饰（漂浮水果 + 点纹） -->
    <div class="mobile-deco" aria-hidden="true">
      <span class="md md-1">🥑</span>
      <span class="md md-2">🍓</span>
      <span class="md md-3">🦐</span>
    </div>
    <div class="login-card">
      <div class="card-left">
        <!-- 装饰：点状纹样 / 叶片线条 / 漂浮水果 -->
        <div class="left-pattern" />
        <svg class="left-leaf" viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <path
            d="M24 11C32.5 16.5 36.5 26 33.5 33C30.5 40 17.5 40 14.5 33C11.5 26 15.5 16.5 24 11Z"
            stroke="currentColor"
            stroke-width="1.2"
          />
          <path d="M24 13.5V36.5" stroke="currentColor" stroke-width="1.2" />
        </svg>
        <div class="left-deco deco-1">🥑</div>
        <div class="left-deco deco-2">🍓</div>
        <div class="left-deco deco-3">🦐</div>

        <div class="brand-big">鲜达<br /><span>生鲜</span></div>
        <ul class="brand-points">
          <li><el-icon><Clock /></el-icon>半小时达履约保障：承诺时效内送达，超时按规则补偿</li>
          <li><el-icon><Van /></el-icon>全程冷链温控可追溯</li>
          <li><el-icon><Medal /></el-icon>新鲜度分级 · 临期折扣</li>
        </ul>
        <p class="brand-slogan">从产地到餐桌 · 新鲜不隔夜</p>
      </div>
      <div class="card-right">
        <div class="login-mobile-logo">
          <BrandLogo :size="40" />
        </div>
        <p class="mobile-greet">新鲜生活，从这里开始</p>
        <el-tabs v-model="activeTab" stretch>
      <!-- 登录（合并：账号密码 / 手机验证码 / 邮箱验证码 三种方式） -->
      <el-tab-pane label="登录" name="login">
        <el-radio-group v-model="loginMethod" class="login-method">
          <el-radio-button value="password">账号密码</el-radio-button>
          <el-radio-button value="sms">手机验证码</el-radio-button>
          <el-radio-button v-if="emailPolicy.enabled" value="email">邮箱验证码</el-radio-button>
        </el-radio-group>

        <!-- 账号密码登录 -->
        <el-form
          v-show="loginMethod === 'password'"
          ref="loginFormRef"
          :model="loginForm"
          :rules="loginRules"
          size="large"
          @keyup.enter="handleLogin"
        >
          <el-form-item prop="username">
            <el-input v-model="loginForm.username" placeholder="用户名 / 手机号 / 邮箱" :prefix-icon="User" clearable />
          </el-form-item>
          <el-form-item prop="password">
            <el-input
              v-model="loginForm.password"
              type="password"
              placeholder="密码"
              :prefix-icon="Lock"
              show-password
              clearable
            />
          </el-form-item>
          <el-form-item v-if="loginCaptchaRequired">
            <div class="captcha-row">
              <el-input v-model="captcha.input" placeholder="图形验证码" maxlength="4" clearable />
              <img
                v-if="captcha.img"
                :src="captcha.img"
                class="captcha-img"
                alt="图形验证码"
                title="点击图片刷新"
                @click="refreshCaptcha"
              />
              <el-button link type="primary" :loading="captchaLoading" @click="refreshCaptcha">刷新</el-button>
            </div>
          </el-form-item>
          <el-button type="primary" class="submit-btn" :loading="loading" @click="handleLogin">
            登 录
          </el-button>
          <div class="forgot-row">
            <el-button link type="primary" @click="openReset">忘记密码？</el-button>
          </div>
        </el-form>

        <!-- 手机验证码登录 -->
        <el-form
          v-show="loginMethod === 'sms'"
          ref="smsFormRef"
          :model="smsForm"
          :rules="smsRules"
          size="large"
          @keyup.enter="handleSmsLogin"
        >
          <el-form-item prop="phone">
            <el-input v-model="smsForm.phone" placeholder="手机号" :prefix-icon="Iphone" clearable />
            <div class="sms-hint">未注册手机号验证通过后将自动注册</div>
          </el-form-item>
          <!-- 图形码在前：它是发送短信的前置校验，先填图形码再点发送 -->
          <el-form-item v-if="smsPolicy.captchaRequired && countdown === 0" label-width="0">
            <div class="code-row">
              <el-input v-model="smsCaptcha.input" placeholder="图形验证码" maxlength="4" clearable />
              <img
                v-if="smsCaptcha.img"
                :src="smsCaptcha.img"
                class="captcha-img"
                alt="图形验证码"
                @click="refreshSmsCaptcha"
              />
              <el-button link type="primary" :loading="smsCaptchaLoading" @click="refreshSmsCaptcha"
                >刷新</el-button
              >
            </div>
          </el-form-item>
          <!-- 验证码发出后图形码即已完成使命：隐藏它，倒计时结束需要重发时自动换新图 -->
          <el-form-item prop="code">
            <div class="code-row">
              <el-input v-model="smsForm.code" placeholder="验证码" maxlength="6" clearable />
              <el-button :disabled="countdown > 0" @click="sendSms('LOGIN', smsForm.phone)">
                {{ countdown > 0 ? countdown + 's' : '发送验证码' }}
              </el-button>
            </div>
          </el-form-item>
          <el-button type="primary" class="submit-btn" :loading="loading" @click="handleSmsLogin">
            登 录
          </el-button>
        </el-form>

        <!-- 邮箱验证码登录 -->
        <el-form
          v-show="loginMethod === 'email'"
          ref="emailFormRef"
          :model="emailForm"
          :rules="emailRules"
          size="large"
          @keyup.enter="handleEmailLogin"
        >
          <el-form-item prop="email">
            <el-input
              v-model="emailForm.email"
              placeholder="邮箱"
              :prefix-icon="Message"
              clearable
            />
            <div class="sms-hint">支持 QQ / 163 / Gmail / Outlook / 企业邮箱；未注册邮箱验证通过后自动注册</div>
          </el-form-item>
          <el-form-item v-if="emailPolicy.captchaRequired && emailCountdown === 0">
            <div class="code-row">
              <el-input v-model="emailCaptcha.input" placeholder="图形验证码" maxlength="4" clearable />
              <img
                v-if="emailCaptcha.img"
                :src="emailCaptcha.img"
                class="captcha-img"
                alt="图形验证码"
                @click="refreshEmailCaptcha"
              />
              <el-button link type="primary" :loading="emailCaptchaLoading" @click="refreshEmailCaptcha"
                >刷新</el-button
              >
            </div>
          </el-form-item>
          <el-form-item prop="code">
            <div class="code-row">
              <el-input v-model="emailForm.code" placeholder="验证码" maxlength="6" clearable />
              <el-button :disabled="emailCountdown > 0" @click="sendEmailCode">
                {{ emailCountdown > 0 ? emailCountdown + 's' : '发送验证码' }}
              </el-button>
            </div>
          </el-form-item>
          <el-button type="primary" class="submit-btn" :loading="loading" @click="handleEmailLogin">
            登 录
          </el-button>
        </el-form>
      </el-tab-pane>

          <!-- 注册 -->
          <el-tab-pane label="注册" name="register" class="reg-pane">
            <el-form
              ref="registerFormRef"
              :model="registerForm"
              :rules="registerRules"
              size="large"
              @keyup.enter="handleRegister"
            >
              <el-form-item prop="username">
                <el-input
                  v-model="registerForm.username"
                  placeholder="用户名（4-20 位）"
                  :prefix-icon="User"
                  clearable
                />
              </el-form-item>
              <el-form-item prop="nickname">
                <el-input
                  v-model="registerForm.nickname"
                  placeholder="昵称（选填）"
                  :prefix-icon="Postcard"
                  clearable
                />
              </el-form-item>
              <el-form-item prop="phone">
                <el-input
                  v-model="registerForm.phone"
                  placeholder="手机号（选填）"
                  :prefix-icon="Iphone"
                  clearable
                />
              </el-form-item>
              <el-form-item label="注册身份">
                <el-radio-group v-model="registerForm.role">
                  <el-radio value="USER">消费者</el-radio>
                  <el-radio value="MERCHANT">商家入驻</el-radio>
                </el-radio-group>
              </el-form-item>
              <el-form-item v-if="registerForm.role === 'MERCHANT'" prop="shopName">
                <el-input
                  v-model="registerForm.shopName"
                  placeholder="店铺名称（商家入驻必填）"
                  :prefix-icon="Shop"
                  clearable
                />
              </el-form-item>
              <el-form-item v-if="registerForm.role === 'USER'" prop="inviteCode">
                <el-input
                  v-model="registerForm.inviteCode"
                  placeholder="邀请码（选填，好友首单后双方各得积分）"
                  maxlength="16"
                  clearable
                />
              </el-form-item>
              <el-form-item prop="password">
                <el-input
                  v-model="registerForm.password"
                  type="password"
                  placeholder="密码（6-20 位）"
                  :prefix-icon="Lock"
                  show-password
                  clearable
                />
              </el-form-item>
              <el-form-item prop="confirmPassword">
                <el-input
                  v-model="registerForm.confirmPassword"
                  type="password"
                  placeholder="确认密码"
                  :prefix-icon="Lock"
                  show-password
                  clearable
                />
              </el-form-item>
              <el-button type="success" class="submit-btn" :loading="loading" @click="handleRegister">
                注 册
              </el-button>
            </el-form>
          </el-tab-pane>
        </el-tabs>
        <p class="panel-foot">鲜达生鲜 · 产地直采 冷链直达</p>
      </div>
    </div>

    <!-- 找回密码弹窗 -->
    <el-dialog v-model="resetVisible" title="找回密码" width="420px">
      <el-form ref="resetFormRef" :model="resetForm" :rules="resetRules" label-width="80px">
        <el-form-item label="手机号" prop="phone">
          <el-input v-model="resetForm.phone" maxlength="11" />
        </el-form-item>
        <p class="reset-hint">重置的是该手机号所绑定账号的密码；新密码需与旧密码不同</p>
        <el-form-item v-if="smsPolicy.captchaRequired" label="图形码">
          <div class="code-row">
            <el-input v-model="smsCaptcha.input" maxlength="4" />
            <img
              v-if="smsCaptcha.img"
              :src="smsCaptcha.img"
              class="captcha-img"
              alt="图形验证码"
              @click="refreshSmsCaptcha"
            />
            <el-button link type="primary" :loading="smsCaptchaLoading" @click="refreshSmsCaptcha"
              >刷新</el-button
            >
          </div>
        </el-form-item>
        <el-form-item label="验证码" prop="code">
          <div class="code-row">
            <el-input v-model="resetForm.code" maxlength="6" />
            <el-button :disabled="countdown > 0" @click="sendSms('RESET', resetForm.phone)">
              {{ countdown > 0 ? countdown + 's' : '发送验证码' }}
            </el-button>
          </div>
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input v-model="resetForm.newPassword" type="password" show-password maxlength="20" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="loading" @click="handleReset">重置密码</el-button>
      </template>
    </el-dialog>

    <!-- 多账号同号：选择账号 -->
    <el-dialog v-model="candidateVisible" title="该手机号绑定了多个账号" width="400px">
      <p class="candidate-tip">同一手机号注册过密码账号和手机号账号时会出现此情况，请选择要登录的账号：</p>
      <el-radio-group v-model="candidateId" class="candidate-list">
        <el-radio v-for="c in candidates" :key="c.id" :value="c.id" border style="width: 100%">
          {{ c.nickname || c.username }}（{{ roleText(c.role) }}）
        </el-radio>
      </el-radio-group>
      <template #footer>
        <el-button @click="candidateVisible = false">取消</el-button>
        <el-button type="primary" :loading="loading" @click="handleCandidateConfirm">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { reactive, ref, onMounted, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { User, Lock, Postcard, Iphone, Shop, Clock, Van, Medal, Message } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { postLoginPath } from '@/utils/safeRedirect'
import {
  smsSend,
  smsLogin,
  smsLoginConfirm,
  smsReset,
  smsResetConfirm,
  fetchCaptcha,
  smsConfig,
  emailConfig,
  emailSend,
  emailLogin
} from '@/api/auth'
import BrandLogo from '@/components/BrandLogo.vue'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const activeTab = ref('login')
const loginMethod = ref('password') // 登录页内切换：password / sms / email
const loading = ref(false)
const loginFormRef = ref(null)
const registerFormRef = ref(null)

const loginForm = reactive({ username: '', password: '' })
const registerForm = reactive({
  username: '',
  nickname: '',
  phone: '',
  role: 'USER',
  shopName: '',
  inviteCode: '',
  password: '',
  confirmPassword: ''
})

const loginRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

const registerRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 4, max: 20, message: '长度需为 4-20 个字符', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 20, message: '长度需为 6-20 个字符', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (rule, value, callback) => {
        if (value !== registerForm.password) callback(new Error('两次输入的密码不一致'))
        else callback()
      },
      trigger: 'blur'
    }
  ],
  phone: [
    {
      validator: (rule, value, callback) => {
        if (value && !/^1[3-9]\d{9}$/.test(value)) callback(new Error('请输入正确的 11 位手机号'))
        else callback()
      },
      trigger: 'blur'
    }
  ],
  shopName: [
    {
      validator: (rule, value, callback) => {
        if (registerForm.role === 'MERCHANT' && !value) callback(new Error('商家入驻需填写店铺名称'))
        else callback()
      },
      trigger: 'blur'
    }
  ]
}

async function handleLogin() {
  try { await loginFormRef.value.validate() } catch { return }
  if (loginCaptchaRequired.value && !captcha.input) {
    ElMessage.warning('请先输入图形验证码')
    return
  }
  loading.value = true
  try {
    await userStore.login({
      username: loginForm.username,
      password: loginForm.password,
      captchaKey: loginCaptchaRequired.value ? captcha.key : undefined,
      captchaCode: loginCaptchaRequired.value ? captcha.input : undefined
    })
    loginFailCount.value = 0
    loginCaptchaRequired.value = false
    ElMessage.success('登录成功')
    // replace 而非 push：回跳后不该在历史里留下登录页，后退应当回到原来的页面
    router.replace(postLoginPath(userStore.role, route.query.redirect))
  } catch (e) {
    // 登录失败：累计次数，达到阈值后要求图形验证码（防暴力破解）
    loginFailCount.value += 1
    if (loginFailCount.value >= 3) {
      loginCaptchaRequired.value = true
      refreshCaptcha()
    }
  } finally {
    loading.value = false
  }
}

async function handleRegister() {
  try { await registerFormRef.value.validate() } catch { return }
  loading.value = true
  try {
    await userStore.register({
      username: registerForm.username,
      nickname: registerForm.nickname,
      phone: registerForm.phone,
      password: registerForm.password,
      role: registerForm.role,
      shopName: registerForm.role === 'MERCHANT' ? registerForm.shopName : undefined,
      // 仅消费者角色提交邀请码，让后端「非法/已用尽邀请码」校验真正生效
      inviteCode:
        registerForm.role === 'USER' ? registerForm.inviteCode?.trim() || undefined : undefined
    })
    ElMessage.success('注册成功，请登录')
    activeTab.value = 'login'
    loginForm.username = registerForm.username
    loginForm.password = ''
    registerFormRef.value.resetFields()
  } finally {
    loading.value = false
  }
}

// ===== 验证码登录 / 找回密码 =====
const smsFormRef = ref(null)
const smsForm = reactive({ phone: '', code: '' })
const smsRules = {
  phone: [{ required: true, message: '请输入手机号', trigger: 'blur' }],
  code: [{ required: true, message: '请输入验证码', trigger: 'blur' }]
}

const resetVisible = ref(false)
const resetFormRef = ref(null)
const resetForm = reactive({ phone: '', code: '', newPassword: '' })
const resetRules = {
  phone: [{ required: true, message: '请输入手机号', trigger: 'blur' }],
  code: [{ required: true, message: '请输入验证码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, max: 20, message: '长度需为 6-20 个字符', trigger: 'blur' }
  ]
}

const candidateVisible = ref(false)
const candidates = ref([])
const candidateId = ref(null)
const candidateMode = ref('login') // login | reset
const candidatePhone = ref('')
const candidateCode = ref('')
const candidateNewPassword = ref('')

const countdown = ref(0)
let cdTimer = null

// ===== 图形验证码（P1-3：防撞库 / 短信轰炸）=====
const captcha = reactive({ key: '', img: '', input: '' })
const captchaLoading = ref(false)
async function refreshCaptcha() {
  captchaLoading.value = true
  try {
    const res = await fetchCaptcha()
    captcha.key = res.data.key
    captcha.img = res.data.image
    captcha.input = ''
  } catch (e) {
    // 验证码加载失败不阻塞其它交互，用户可点「刷新」重试
  } finally {
    captchaLoading.value = false
  }
}
// ===== 短信图形码（仅真实短信通道需要）=====
const smsPolicy = reactive({ mock: true, captchaRequired: false, provider: 'mock' })
const smsCaptcha = reactive({ key: '', img: '', input: '' })
const smsCaptchaLoading = ref(false)

async function refreshSmsCaptcha() {
  if (!smsPolicy.captchaRequired) return
  smsCaptchaLoading.value = true
  try {
    const res = await fetchCaptcha()
    smsCaptcha.key = res.data.key
    smsCaptcha.img = res.data.image
    smsCaptcha.input = ''
  } catch (e) {
    // 加载失败保留旧图，用户可点「刷新」重试
  } finally {
    smsCaptchaLoading.value = false
  }
}

// ===== 邮箱验证码登录（收件人支持任意邮箱域）=====
const emailFormRef = ref(null)
const emailForm = reactive({ email: '', code: '' })
const emailRules = {
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    {
      pattern: /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/,
      message: '邮箱格式不正确',
      trigger: 'blur'
    }
  ],
  code: [{ required: true, message: '请输入验证码', trigger: 'blur' }]
}
const emailPolicy = reactive({ enabled: false, mock: false, captchaRequired: false, provider: 'smtp' })
const emailCaptcha = reactive({ key: '', img: '', input: '' })
const emailCaptchaLoading = ref(false)
const emailCountdown = ref(0)
let emailTimer = null

async function refreshEmailCaptcha() {
  if (!emailPolicy.captchaRequired) return
  emailCaptchaLoading.value = true
  try {
    const res = await fetchCaptcha()
    emailCaptcha.key = res.data.key
    emailCaptcha.img = res.data.image
    emailCaptcha.input = ''
  } catch (e) {
    // 加载失败保留旧图，用户可手动刷新
  } finally {
    emailCaptchaLoading.value = false
  }
}

function startEmailCountdown() {
  emailCountdown.value = 60
  clearInterval(emailTimer)
  emailTimer = setInterval(() => {
    emailCountdown.value -= 1
    if (emailCountdown.value <= 0) {
      clearInterval(emailTimer)
      refreshEmailCaptcha()
    }
  }, 1000)
}

async function sendEmailCode() {
  const email = (emailForm.email || '').trim()
  if (!email) {
    ElMessage.warning('请先填写邮箱')
    return
  }
  if (!/^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/.test(email)) {
    ElMessage.warning('请输入正确的邮箱')
    return
  }
  const needCaptcha = emailPolicy.captchaRequired
  if (needCaptcha && !emailCaptcha.input) {
    ElMessage.warning('请输入图形验证码')
    return
  }
  try {
    const payload = { email, scene: 'LOGIN' }
    if (needCaptcha) {
      payload.captchaKey = emailCaptcha.key
      payload.captchaCode = emailCaptcha.input
    }
    const res = await emailSend(payload)
    ElMessage.success('验证码已发送' + (res.data.code ? `（演示）：${res.data.code}` : ''))
    if (needCaptcha) refreshEmailCaptcha()
    startEmailCountdown()
  } catch (e) {
    if (needCaptcha) refreshEmailCaptcha()
  }
}

async function handleEmailLogin() {
  try { await emailFormRef.value.validate() } catch { return }
  loading.value = true
  try {
    const res = await emailLogin({ email: emailForm.email, code: emailForm.code })
    userStore.setAuth(res.data.token, res.data.user)
    if (res.data.registered) {
      ElMessage.success(`该邮箱首次登录，已自动注册（账号：${res.data.generatedUsername}）`)
    }
    afterLogin(res.data.user)
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  refreshCaptcha()
  try {
    const res = await smsConfig()
    smsPolicy.mock = !!res.data.mock
    smsPolicy.captchaRequired = !!res.data.captchaRequired
    smsPolicy.provider = res.data.provider || 'mock'
    if (smsPolicy.captchaRequired) refreshSmsCaptcha()
  } catch (e) {
    // 配置接口异常时按演示模式处理，不阻塞登录
  }
  try {
    const res = await emailConfig()
    emailPolicy.enabled = !!res.data.enabled
    emailPolicy.mock = !!res.data.mock
    emailPolicy.captchaRequired = !!res.data.captchaRequired
    emailPolicy.provider = res.data.provider || 'smtp'
    if (emailPolicy.enabled && emailPolicy.captchaRequired) refreshEmailCaptcha()
  } catch (e) {
    // 邮箱通道未配置时隐藏入口，不影响其他登录方式
  }
})

// 支持从「商家入驻」等入口带 query 直达注册页并预选身份
function applyEntryQuery() {
  const q = route.query || {}
  if (q.role === 'MERCHANT') {
    registerForm.role = 'MERCHANT'
    activeTab.value = 'register'
  } else if (q.tab === 'register') {
    activeTab.value = 'register'
  }
}
watch(() => route.query, applyEntryQuery, { immediate: true })

// 密码登录连续失败达到阈值后要求图形验证码，成功即复位
const loginFailCount = ref(0)
const loginCaptchaRequired = ref(false)

function roleText(role) {
  if (role === 'MERCHANT') return '商家'
  if (role === 'ADMIN') return '管理员'
  return '消费者'
}

function startCountdown() {
  countdown.value = 60
  clearInterval(cdTimer)
  cdTimer = setInterval(() => {
    countdown.value -= 1
    if (countdown.value <= 0) {
      clearInterval(cdTimer)
      // 上次发送已把图形码用掉，重新显示时必须是新图
      refreshSmsCaptcha()
    }
  }, 1000)
}

async function sendSms(scene, phone) {
  if (!phone) {
    ElMessage.warning('请先填写手机号')
    return
  }
  if (!/^1[3-9]\d{9}$/.test(phone)) {
    ElMessage.warning('请输入正确的 11 位手机号')
    return
  }
  const needCaptcha = smsPolicy.captchaRequired && (scene === 'LOGIN' || scene === 'RESET')
  if (needCaptcha && !smsCaptcha.input) {
    ElMessage.warning('请输入图形验证码')
    return
  }
  try {
    const payload = { phone, scene }
    if (needCaptcha) {
      payload.captchaKey = smsCaptcha.key
      payload.captchaCode = smsCaptcha.input
    }
    const res = await smsSend(payload)
    ElMessage.success('验证码已发送' + (res.data.code ? `（演示）：${res.data.code}` : ''))
    if (needCaptcha) refreshSmsCaptcha()
    startCountdown()
  } catch (e) {
    // 发送失败（含频控/图形码错误）：刷新图形码后由用户重试
    if (needCaptcha) refreshSmsCaptcha()
  }
}

function afterLogin(user) {
  userStore.setAuth(userStore.token, user)
  ElMessage.success('登录成功')
  router.replace(postLoginPath(user.role, route.query.redirect))
}

async function handleSmsLogin() {
  try { await smsFormRef.value.validate() } catch { return }
  loading.value = true
  try {
    const res = await smsLogin({ phone: smsForm.phone, code: smsForm.code })
    if (res.data.needSelect) {
      candidateMode.value = 'login'
      candidates.value = res.data.candidates
      candidateId.value = null
      candidatePhone.value = smsForm.phone
      candidateCode.value = smsForm.code
      candidateVisible.value = true
    } else {
      userStore.setAuth(res.data.token, res.data.user)
      if (res.data.registered) {
        ElMessage.success(`该手机号首次登录，已自动注册（账号：${res.data.generatedUsername}）`)
      }
      afterLogin(res.data.user)
    }
  } finally {
    loading.value = false
  }
}

function openReset() {
  Object.assign(resetForm, { phone: '', code: '', newPassword: '' })
  resetVisible.value = true
}

async function handleReset() {
  try { await resetFormRef.value.validate() } catch { return }
  loading.value = true
  try {
    const res = await smsReset({
      phone: resetForm.phone,
      code: resetForm.code,
      newPassword: resetForm.newPassword
    })
    if (res.data.needSelect) {
      candidateMode.value = 'reset'
      candidates.value = res.data.candidates
      candidateId.value = null
      candidatePhone.value = resetForm.phone
      candidateCode.value = resetForm.code
      candidateNewPassword.value = resetForm.newPassword
      candidateVisible.value = true
    } else {
      ElMessage.success('密码已重置，请用新密码登录')
      resetVisible.value = false
      activeTab.value = 'login'
    }
  } finally {
    loading.value = false
  }
}

async function handleCandidateConfirm() {
  if (!candidateId.value) {
    ElMessage.warning('请选择账号')
    return
  }
  loading.value = true
  try {
    if (candidateMode.value === 'login') {
      const res = await smsLoginConfirm({
        phone: candidatePhone.value,
        code: candidateCode.value,
        userId: candidateId.value
      })
      userStore.setAuth(res.data.token, res.data.user)
      afterLogin(res.data.user)
    } else {
      await smsResetConfirm({
        phone: candidatePhone.value,
        code: candidateCode.value,
        userId: candidateId.value,
        newPassword: candidateNewPassword.value
      })
      ElMessage.success('密码已重置，请用新密码登录')
      candidateVisible.value = false
      resetVisible.value = false
      activeTab.value = 'login'
    }
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48px;
  background:
    radial-gradient(circle at 10% 16%, var(--bg-hover), transparent 24%),
    radial-gradient(circle at 90% 86%, var(--bg-hover), transparent 22%),
    var(--bg-page);
}

/* ===== 居中卡片：四周留白较多（左右尤其明显） ===== */
.login-card {
  width: min(880px, calc(100% - 120px));
  /* 自适应高度：以最小高度保证两页签视觉接近，内容多（如注册）时自动撑高，避免截断需滚动 */
  min-height: 620px;
  max-height: calc(100vh - 64px);
  height: auto;
  display: flex;
  border-radius: 14px;
  overflow: hidden;
  box-shadow: 0 24px 64px rgba(15, 90, 50, 0.16);
}

/* ----- 左侧品牌区（较宽约 60%，品牌绿底） ----- */
.card-left {
  flex: 0 0 60%;
  position: relative;
  overflow: hidden;
  background: linear-gradient(
    160deg,
    var(--brand-green-hover) 0%,
    var(--brand-green-deep) 58%,
    var(--brand-green-dark) 100%
  );
  color: var(--text-invert);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: space-between;
  padding: 88px 32px 52px;
}

/* 点状纹样（白） */
.left-pattern {
  position: absolute;
  inset: 0;
  background-image: radial-gradient(rgba(255, 255, 255, 0.18) 1.2px, transparent 1.2px);
  background-size: 26px 26px;
  mask-image: radial-gradient(circle at 22% 20%, rgba(0, 0, 0, 0.9), transparent 68%);
  -webkit-mask-image: radial-gradient(circle at 22% 20%, rgba(0, 0, 0, 0.9), transparent 68%);
  pointer-events: none;
}

/* 叶片线条（白） */
.left-leaf {
  position: absolute;
  left: -46px;
  bottom: -56px;
  width: 230px;
  height: 230px;
  color: #fff;
  transform: rotate(26deg);
  opacity: 0.25;
  pointer-events: none;
}

/* 漂浮水果（静态，不设动画避免抖动） */
.left-deco {
  position: absolute;
  font-size: 46px;
  opacity: 0.4;
  user-select: none;
  pointer-events: none;
}
.left-deco.deco-1 {
  top: 9%;
  right: 11%;
}
.left-deco.deco-2 {
  top: 20%;
  left: 7%;
  font-size: 36px;
}
.left-deco.deco-3 {
  bottom: 13%;
  right: 15%;
  font-size: 40px;
}

.brand-big {
  position: relative;
  z-index: 1;
  font-size: 88px;
  line-height: 1.16;
  font-weight: 800;
  letter-spacing: 8px;
  color: #fff;
  text-shadow: 0 3px 22px rgba(4, 74, 43, 0.4);
}

.brand-big span {
  display: block;
  padding-left: 60px;
  color: var(--brand-green-mint);
  font-weight: 700;
}

/* 特性胶囊：半透明白 */
.brand-points {
  position: relative;
  z-index: 1;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin: 0;
  padding: 0;
}

.brand-points li {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 24px;
  border-radius: var(--radius-full);
  background: var(--overlay-soft);
  border: 1px solid rgba(255, 255, 255, 0.28);
  backdrop-filter: blur(2px);
  color: #fff;
  font-size: var(--fs-base);
  font-weight: 500;
  letter-spacing: 1.5px;
}

.brand-points .el-icon {
  font-size: var(--fs-md);
  color: var(--brand-green-mint);
}

.brand-slogan {
  position: relative;
  z-index: 1;
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 3px;
  color: rgba(255, 255, 255, 0.82);
}

/* ----- 右侧登录区（较窄约 40%，白底） ----- */
.card-right {
  flex: 1 1 40%;
  position: relative;
  background: var(--bg-card);
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 48px 40px;
  overflow-y: auto;
}

/* 注册表单项较多：收紧间距，保证与登录页同卡片高度内放得下 */
.card-right :deep(.reg-pane .el-form-item) {
  margin-bottom: 12px;
}

/* 登录页内「三种方式」切换器：三等分铺满，避免挤压溢出 */
.login-method {
  width: 100%;
  margin-bottom: 20px;
}
.card-right :deep(.login-method .el-radio-button) {
  flex: 1 1 0;
}
.card-right :deep(.login-method .el-radio-button__inner) {
  width: 100%;
  padding-left: 0;
  padding-right: 0;
  font-size: var(--fs-base);
  font-weight: 600;
  letter-spacing: 1px;
}

.card-right :deep(.el-tabs) {
  position: relative;
  z-index: 1;
}
.card-right :deep(.el-tabs__header) {
  margin-bottom: 20px;
}
.card-right :deep(.el-tabs__item) {
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 1px;
}

.panel-foot {
  position: relative;
  z-index: 1;
  margin: 28px 0 0;
  text-align: center;
  font-size: var(--fs-xs);
  font-weight: 500;
  letter-spacing: 3px;
  color: #2f7d4f;
}

/* 下划线式输入框（白底）：透明底、绿色下边框 */
.card-right :deep(.el-form-item) {
  margin-bottom: 22px;
}
.card-right :deep(.el-input__wrapper) {
  background: transparent;
  box-shadow: none;
  border-radius: 0;
  border-bottom: 1px solid rgba(13, 128, 54, 0.35);
  padding: 0 4px;
  transition: border-color 0.2s ease;
}
.card-right :deep(.el-input__wrapper.is-focus) {
  border-bottom-color: var(--brand-green);
  border-bottom-width: 2px;
}
.card-right :deep(.el-input__wrapper:hover:not(.is-focus)) {
  border-bottom-color: rgba(13, 128, 54, 0.65);
}
.card-right :deep(.el-input__inner) {
  color: #1f2d3d;
  height: 42px;
  font-size: 15px;
  letter-spacing: 0.5px;
}
.card-right :deep(.el-input__inner::placeholder) {
  color: rgba(31, 45, 61, 0.42);
}
.card-right :deep(.el-input__prefix .el-icon) {
  color: var(--brand-green);
}

/* 发送验证码按钮：绿色描边 */
.card-right :deep(.code-row .el-button) {
  background: transparent;
  border-color: var(--brand-green);
  color: var(--brand-green);
}
.card-right :deep(.code-row .el-button:hover:not(:disabled)) {
  background: var(--brand-green-tint);
  border-color: var(--brand-green);
  color: var(--brand-green);
}

/* 胶囊登录按钮：实色品牌绿 */
.submit-btn {
  position: relative;
  z-index: 1;
  width: 100%;
  margin-top: 28px;
  height: 44px;
  border: none;
  border-radius: var(--radius-full);
  font-size: var(--fs-md);
  font-weight: 600;
  letter-spacing: 6px;
  background: linear-gradient(135deg, var(--brand-green-identity) 0%, var(--brand-green) 100%);
  color: #fff;
  box-shadow: 0 10px 22px rgba(4, 74, 43, 0.32);
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}
.submit-btn:hover,
.submit-btn:focus {
  background: linear-gradient(135deg, var(--brand-green) 0%, var(--brand-green-deep) 100%);
  color: #fff;
  transform: translateY(-1px);
  box-shadow: 0 14px 28px rgba(4, 74, 43, 0.4);
}
.submit-btn:active {
  transform: translateY(0);
}

.forgot-row {
  position: relative;
  z-index: 1;
  margin-top: 16px;
  text-align: center;
}
.forgot-row :deep(.el-button.is-link) {
  color: var(--brand-green);
  font-size: var(--fs-sm);
}
.forgot-row :deep(.el-button.is-link:hover) {
  color: var(--brand-green-deep);
}


.login-mobile-logo {
  display: none;
  justify-content: center;
  margin-bottom: 6px;
}

.mobile-greet {
  display: none;
  margin: 2px 0 18px;
  text-align: center;
  font-size: 20px;
  font-weight: 700;
  letter-spacing: 1px;
  color: var(--brand-green);
}

/* 移动端背景装饰容器（桌面隐藏） */
.mobile-deco {
  display: none;
}

.code-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.sms-hint {
  width: 100%;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.4;
  margin-top: -2px;
}

/* 图形验证码行：输入框 + 图片 + 刷新 */
.captcha-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}
.captcha-row .el-input {
  flex: 1;
}
.captcha-img {
  height: 42px;
  width: 108px;
  border: 1px solid var(--border-1);
  border-radius: 6px;
  cursor: pointer;
  object-fit: cover;
  flex-shrink: 0;
}
.captcha-row .el-button {
  flex-shrink: 0;
}

.reset-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.4;
  margin: -8px 0 12px;
}

.code-row .el-button {
  flex-shrink: 0;
  height: 42px;
}

.candidate-tip {
  margin: 0 0 10px;
  font-size: var(--fs-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.6;
}
.candidate-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

@media (max-width: 768px) {
  /* 移动端：页面背景用电脑端卡片的绿色渐变，登录内容收进一张白色圆角卡片 */
  .login-page {
    position: relative;
    overflow: hidden;
    padding: 28px 20px;
    background: linear-gradient(
      160deg,
      var(--brand-green-hover) 0%,
      var(--brand-green-deep) 58%,
      var(--brand-green-dark) 100%
    );
  }
  /* 背景点纹 + 漂浮水果装饰 */
  .mobile-deco {
    display: block;
    position: absolute;
    inset: 0;
    pointer-events: none;
  }
  .mobile-deco::before {
    content: '';
    position: absolute;
    inset: 0;
    background-image: radial-gradient(var(--overlay-mid) 1.2px, transparent 1.2px);
    background-size: 24px 24px;
    mask-image: radial-gradient(circle at 20% 12%, rgba(0, 0, 0, 0.9), transparent 70%);
    -webkit-mask-image: radial-gradient(circle at 20% 12%, rgba(0, 0, 0, 0.9), transparent 70%);
  }
  .md {
    position: absolute;
    font-size: 46px;
    opacity: 0.32;
  }
  .md-1 {
    top: 7%;
    left: 10%;
  }
  .md-2 {
    bottom: 10%;
    right: 8%;
    font-size: 36px;
  }
  .md-3 {
    top: 16%;
    right: 12%;
    font-size: 40px;
  }
  .login-card {
    position: relative;
    width: min(400px, 100%);
    height: auto;
    min-height: auto;
    border-radius: var(--radius-lg);
    flex-direction: column;
    border: 1px solid rgba(255, 255, 255, 0.6);
    box-shadow: 0 22px 56px rgba(4, 74, 43, 0.45);
  }
  .card-left {
    display: none;
  }
  .card-right {
    padding: 30px 24px 28px;
    border-radius: var(--radius-lg);
  }
  .login-mobile-logo {
    display: flex;
  }
  .mobile-greet {
    display: block;
  }
}
</style>

