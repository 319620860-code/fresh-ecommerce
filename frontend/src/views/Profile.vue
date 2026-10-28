<template>
  <div class="profile-page page-container">
    <div class="page-head">
      <span class="page-title">个人中心</span>
      <span class="page-sub">管理你的账号、订单与地址</span>
    </div>

    <el-empty v-if="!userStore.isLoggedIn" description="登录后查看个人中心">
      <el-button type="primary" @click="$router.push('/login')">去登录</el-button>
    </el-empty>

    <template v-else>
      <!-- 用户信息卡 -->
      <el-card class="custom-card profile-card">
        <div class="profile-head">
          <el-avatar :size="64" :src="userStore.userInfo?.avatar">
            {{ (userStore.userInfo?.nickname || 'U').charAt(0) }}
          </el-avatar>
          <div class="profile-meta">
            <div class="profile-name">
              {{ userStore.userInfo?.nickname || '用户' }}
              <el-tag size="small" round :type="roleTagType">{{ roleText }}</el-tag>
            </div>
            <div class="profile-sub">账号：{{ userStore.userInfo?.username }}</div>
          </div>
        </div>
      </el-card>

      <!-- 会员中心：品牌会员卡 -->
      <section class="member-card" v-if="memberData">
        <div class="mc-main">
          <div class="mc-tier">
            <span class="mc-tier-badge">{{ memberData.levelName }}</span>
            <span class="mc-rate" v-if="memberRateLabel">全场会员价 {{ memberRateLabel }}</span>
          </div>
          <div class="mc-title">
            {{ userStore.userInfo?.nickname || '鲜达会员' }}
            <span class="mc-brand">FRESH MEMBER</span>
          </div>
          <div class="mc-progress" v-if="memberData.gapToNext != null">
            <div class="mc-bar">
              <span :style="{ width: growthPercent + '%' }" />
            </div>
            <div class="mc-tip">
              <span>成长值 {{ memberData.growth }} / {{ memberData.nextGrowthMin }}</span>
              <span>再获 {{ memberData.gapToNext }} 成长值升级{{ memberData.nextLevelName }}<template v-if="nextBenefitLabel">（{{ nextBenefitLabel }}）</template></span>
            </div>
          </div>
          <div class="mc-progress" v-else>
            <div class="mc-tip"><span>已是最高等级会员，尊享全部权益</span></div>
          </div>
          <!-- 会员日 + 复购价值（复购留存抓手显性化 6b/6c） -->
          <div class="mc-memberday" v-if="memberData.memberDayLabel">
            <span class="md-badge" :class="{ today: memberData.isMemberDay }">
              {{ memberData.isMemberDay ? '今天会员日' : '会员日 ' + memberData.memberDayLabel }}
            </span>
            <span class="md-benefit">{{ memberData.memberDayBenefit }}</span>
            <span class="md-next" v-if="!memberData.isMemberDay">距会员日还有 {{ memberData.daysToMemberDay }} 天</span>
          </div>
          <div class="mc-repurchase" v-if="memberData.myRepurchase">
            <span class="rp-text">
              你近 {{ memberData.myRepurchase.windowDays }} 天复购
              <b>{{ memberData.myRepurchase.count }}</b> 次<template v-if="memberData.myRepurchase.showPlatformAvg">
                ；全平台会员平均 {{ memberData.myRepurchase.memberAvg }} 次</template
              >
            </span>
          </div>
        </div>
        <div class="mc-stats">
          <!-- D5 权益透明：已省金额一页清（会员折扣 + 券抵扣，后端聚合） -->
          <div class="mc-stat" v-if="memberData.totalSaved != null && Number(memberData.totalSaved) > 0">
            <b>¥{{ memberData.totalSaved }}</b>
            <span>累计已省</span>
          </div>
          <div class="mc-stat" v-if="memberData.savedThisYear != null && Number(memberData.savedThisYear) > 0">
            <b>¥{{ memberData.savedThisYear }}</b>
            <span>本年已省</span>
          </div>
          <div class="mc-stat">
            <b>{{ memberData.points }}</b>
            <span>积分</span>
          </div>
          <div class="mc-stat">
            <b>{{ memberData.growth }}</b>
            <span>成长值</span>
          </div>
          <div class="mc-stat">
            <b>{{ memberData.pointsRate }}</b>
            <span>积分倍率</span>
          </div>
        </div>
        <i class="mc-ring mc-ring-1" aria-hidden="true" />
        <i class="mc-ring mc-ring-2" aria-hidden="true" />
      </section>

      <!-- 优惠券（领券中心 + 我的券包） -->
      <el-card class="custom-card coupon-panel">
        <div class="section-head">
          <h3 class="section-title">优惠券</h3>
          <div class="head-actions">
            <span class="coupon-count">可领 {{ claimable.length }} · 券包 {{ myUnused.length }}</span>
            <el-button size="small" text @click="loadCoupons">刷新</el-button>
          </div>
        </div>
        <div v-loading="couponLoading">
          <div class="coupon-sub"><i class="sub-dot" />领券中心</div>
          <div v-if="!claimable.length" class="coupon-empty">暂无可领取的优惠券</div>
          <div class="coupon-grid">
            <div
              v-for="c in claimable"
              :key="c.id"
              class="ticket"
              :class="{ exhausted: c.claimableLeft <= 0 && c.claimedByMe < c.perLimit, claimed: c.claimedByMe >= c.perLimit, locked: c.levelLocked }"
            >
              <span v-if="c.levelLocked" class="tk-lock">◆ {{ levelName(c.memberLevelId) }}专享</span>
              <div class="tk-amount">
                <b>{{ couponFace(c) }}</b>
                <span>{{ couponCond(c) }}</span>
              </div>
              <div class="tk-body">
                <div class="tk-name">{{ c.name }}</div>
                <div class="tk-note">
                  {{ couponNote(c) }}
                </div>
              </div>
              <div class="tk-action">
                <el-button
                  size="small"
                  type="primary"
                  round
                  :disabled="c.claimableLeft <= 0 || c.levelLocked"
                  :loading="claimingId === c.id"
                  @click="onClaim(c)"
                >
                  {{ c.levelLocked ? `${levelName(c.memberLevelId)}可领` : c.claimedByMe >= c.perLimit ? '已领取' : c.claimableLeft <= 0 ? '已领完' : '领取' }}
                </el-button>
              </div>
            </div>
          </div>

          <div class="coupon-sub"><i class="sub-dot" />我的券包<em>{{ myUnused.length }}</em></div>
          <div v-if="!myUnused.length" class="coupon-empty">暂无可用券，去领取吧</div>
          <div class="coupon-grid">
            <div v-for="c in myUnused" :key="'u' + c.id" class="ticket mine">
              <div class="tk-amount">
                <b>{{ couponFace(c) }}</b>
                <span>{{ couponCond(c) }}</span>
              </div>
              <div class="tk-body">
                <div class="tk-name">{{ c.name }}</div>
                <div class="tk-note">
                  <span class="tk-flag">待使用</span>
                  <span>有效期至 {{ (c.expireAt || '').slice(0, 10) }}</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </el-card>

      <!-- 常用功能 -->
      <el-card class="custom-card">
        <h3 class="section-title">常用功能</h3>
        <div class="entry-grid">
          <div class="entry-item" @click="$router.push('/orders')">
            <span class="entry-icon"><el-icon :size="20"><Tickets /></el-icon></span>
            <span class="entry-label">我的订单</span>
          </div>
          <div class="entry-item" @click="$router.push('/cart')">
            <span class="entry-icon"><el-icon :size="20"><ShoppingCart /></el-icon></span>
            <span class="entry-label">购物车</span>
          </div>
          <div class="entry-item" @click="$router.push('/products')">
            <span class="entry-icon"><el-icon :size="20"><Apple /></el-icon></span>
            <span class="entry-label">继续购物</span>
          </div>
          <div class="entry-item" @click="$router.push('/promotion?type=seckill')">
            <span class="entry-icon"><el-icon :size="20"><AlarmClock /></el-icon></span>
            <span class="entry-label">限时秒杀</span>
          </div>
          <div v-if="userStore.role === 'MERCHANT'" class="entry-item" @click="$router.push('/merchant/dashboard')">
            <span class="entry-icon"><el-icon :size="20"><Shop /></el-icon></span>
            <span class="entry-label">商家中心</span>
          </div>
          <div v-if="userStore.role === 'ADMIN'" class="entry-item" @click="$router.push('/admin/dashboard')">
            <span class="entry-icon"><el-icon :size="20"><Setting /></el-icon></span>
            <span class="entry-label">管理后台</span>
          </div>
        </div>
      </el-card>

      <!-- 收货地址 -->
      <el-card class="custom-card addr-section">
        <div class="section-head">
          <h3 class="section-title">收货地址</h3>
          <el-button type="primary" size="small" @click="onAddAddress">新增收货地址</el-button>
        </div>
        <div v-loading="addressLoading">
          <el-empty v-if="!addressLoading && !addresses.length" description="还没有收货地址，下单前请先添加" :image-size="60">
            <el-button type="primary" size="small" @click="onAddAddress">新增收货地址</el-button>
          </el-empty>

          <div v-for="addr in addresses" :key="addr.id" class="addr-item" :class="{ active: addr.isDefault === 1 }">
            <div class="addr-main">
          <div class="addr-line">
              <span class="addr-receiver">{{ addr.receiver }}</span>
              <span class="addr-phone">{{ maskPhone(addr.phone) }}</span>
                <el-tag v-if="addr.isDefault === 1" type="success" size="small" round>默认</el-tag>
                <el-tag v-if="addr.inColdZone === 1" type="primary" size="small" round effect="plain">冷链区</el-tag>
              </div>
              <div class="addr-detail">{{ fullAddress(addr) }}</div>
              <div v-if="addr.latitude != null && addr.longitude != null" class="addr-geo-tag">
                定位 {{ Number(addr.latitude).toFixed(4) }}, {{ Number(addr.longitude).toFixed(4) }}
                · 该地址参与就近派单与配送半径校验
              </div>
            </div>
            <div class="addr-actions">
              <el-button v-if="addr.isDefault !== 1" size="small" text @click="onSetDefault(addr)">设为默认</el-button>
              <el-button size="small" text @click="onEditAddress(addr)">编辑</el-button>
              <el-button size="small" text type="danger" @click="onRemoveAddress(addr)">删除</el-button>
            </div>
          </div>
        </div>
      </el-card>

      <!-- 手机绑定 -->
      <el-card class="custom-card">
        <h3 class="section-title">手机绑定</h3>
        <div class="bind-row">
          <span class="bind-phone">
            当前绑定：{{ userStore.userInfo?.phone ? maskPhone(userStore.userInfo.phone) : '未绑定手机号' }}
          </span>
          <el-button size="small" type="primary" plain @click="openBindDialog">
            {{ userStore.userInfo?.phone ? '更换手机号' : '绑定手机号' }}
          </el-button>
        </div>
        <p class="bind-hint">绑定后可用于验证码登录与找回密码；每个手机号仅可绑定一个账号</p>
      </el-card>

      <!-- 修改密码 -->
      <el-card class="custom-card">
        <h3 class="section-title">登录密码</h3>
        <p class="change-phone">验证码将发送至：{{ userStore.userInfo?.phone ? maskPhone(userStore.userInfo.phone) : '（未绑定手机号，请先在上方绑定）' }}</p>
        <p class="change-phone">设置密码后，即可用「手机号或用户名 + 密码」登录，无须每次输入短信验证码。</p>
        <div class="change-row">
          <el-input v-model="changeForm.code" placeholder="验证码" maxlength="6" clearable />
          <el-button :disabled="changeCountdown > 0" @click="sendChangeCode">
            {{ changeCountdown > 0 ? changeCountdown + 's' : '获取验证码' }}
          </el-button>
        </div>
        <el-input
          v-model="changeForm.newPassword"
          placeholder="新密码（6-20 位）"
          type="password"
          show-password
          maxlength="20"
          class="change-pwd-input"
        />
        <el-button type="primary" :loading="changing" @click="onChangePassword">确认修改</el-button>
      </el-card>

      <!-- 账号操作 -->
      <el-card class="custom-card">
        <h3 class="section-title">账号</h3>
        <p class="change-phone">登录用户名：{{ userStore.userInfo?.username || '—' }}（手机号验证码注册的账号，可直接用手机号 + 密码登录）</p>
        <div class="account-actions">
          <el-button type="danger" plain @click="onLogout">退出登录</el-button>
          <el-button type="danger" plain @click="onDeactivate">注销账号</el-button>
        </div>
      </el-card>

      <!-- 新增/编辑地址弹窗 -->
      <el-dialog
        v-model="addressDialogVisible"
        :title="editingAddressId ? '编辑收货地址' : '新增收货地址'"
        width="460px"
      >
        <el-form ref="addressFormRef" :model="addressForm" :rules="addressRules" label-width="90px">
          <el-form-item label="收货人" prop="receiver">
            <el-input v-model="addressForm.receiver" maxlength="20" />
          </el-form-item>
          <el-form-item label="电话" prop="phone">
            <el-input v-model="addressForm.phone" maxlength="11" />
          </el-form-item>
          <el-form-item label="所在地区" required>
            <div class="region-row">
              <el-input v-model="addressForm.province" placeholder="省" style="flex: 1" />
              <el-input v-model="addressForm.city" placeholder="市" style="flex: 1" />
              <el-input v-model="addressForm.district" placeholder="区/县" style="flex: 1" />
            </div>
          </el-form-item>
          <el-form-item label="详细地址" prop="detail">
            <el-input v-model="addressForm.detail" type="textarea" :rows="2" maxlength="100" />
          </el-form-item>
          <el-form-item label="冷链配送">
            <el-checkbox v-model="addressForm.inColdZone" :true-label="1" :false-label="0"
              >该地址位于冷链配送覆盖区域</el-checkbox
            >
          </el-form-item>
          <el-form-item label="默认地址">
            <el-checkbox v-model="addressForm.isDefault" :true-label="1" :false-label="0"
              >设为默认收货地址</el-checkbox
            >
          </el-form-item>
          <el-form-item label="定位坐标">
            <div class="addr-geo-row">
              <el-input v-model="addressForm.latitude" placeholder="纬度，如 30.6586" clearable />
              <el-input v-model="addressForm.longitude" placeholder="经度，如 104.0650" clearable />
            </div>
            <p class="addr-geo-hint">
              选填。填写后该地址按直线距离就近派单并校验商家配送半径；留空则不参与派单。
            </p>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="addressDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="savingAddress" @click="onSaveAddress">保存</el-button>
        </template>
      </el-dialog>

      <!-- 绑定/更换手机号弹窗 -->
      <el-dialog v-model="bindDialogVisible" :title="bindTitle" width="420px">
        <el-form label-width="80px">
          <el-form-item label="新手机号">
            <el-input v-model="bindForm.phone" maxlength="11" placeholder="请输入 11 位手机号" clearable />
          </el-form-item>
          <el-form-item label="验证码">
            <div class="dialog-code-row">
              <el-input v-model="bindForm.code" maxlength="6" placeholder="短信验证码" clearable />
              <el-button :disabled="bindCountdown > 0" @click="sendBindCode">
                {{ bindCountdown > 0 ? bindCountdown + 's' : '发送验证码' }}
              </el-button>
            </div>
          </el-form-item>
        </el-form>
        <p class="bind-hint">验证码将发送到上方新手机号；演示模式直接回显验证码</p>
        <template #footer>
          <el-button @click="bindDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="binding" @click="onBindPhone">确认绑定</el-button>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { maskPhone } from '@/utils/phone'
import { isSafeInternalPath } from '@/utils/nav'
import {
  addressList,
  addressAdd,
  addressUpdate,
  addressRemove,
  addressSetDefault
} from '@/api/address'
import { smsSend, smsChange, bindPhone, deactivateAccount } from '@/api/auth'
import { memberInfo } from '@/api/member'
import { couponClaimable, couponClaim, myCoupons } from '@/api/coupon'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const roleText = computed(() => {
  if (userStore.role === 'MERCHANT') return '商家'
  if (userStore.role === 'ADMIN') return '管理员'
  return '消费者'
})

const roleTagType = computed(() => {
  if (userStore.role === 'MERCHANT') return 'warning'
  if (userStore.role === 'ADMIN') return 'danger'
  return 'success'
})

// ===== 会员中心 =====
const memberData = ref(null)
const memberRateLabel = computed(() => {
  const r = Number(memberData.value?.discountRate || 1)
  if (r >= 1) return ''
  return (r * 10).toFixed(1).replace(/\.0$/, '') + '折'
})
// 下一档等级权益预览（引导升级）
const nextBenefitLabel = computed(() => {
  const d = memberData.value
  if (!d || d.nextLevelName == null) return ''
  const rate = Number(d.nextDiscountRate || 1)
  const parts = []
  if (rate < 1) parts.push((rate * 10).toFixed(1).replace(/\.0$/, '') + '折')
  parts.push(`积分${Number(d.nextPointsRate || 1)}倍`)
  return parts.join(' · ')
})
const growthPercent = computed(() => {
  if (!memberData.value || memberData.value.gapToNext == null) return 100
  const cur = Number(memberData.value.growth || 0)
  const next = Number(memberData.value.nextGrowthMin || 0)
  if (next <= 0) return 100
  return Math.min(100, Math.round((cur / next) * 100))
})

async function loadMember() {
  try {
    const res = await memberInfo()
    memberData.value = res.data
  } catch (e) {
    memberData.value = null
  }
}

// ===== 优惠券（领券中心 + 我的券包） =====
const claimable = ref([])
const myUnused = ref([])
const couponLoading = ref(false)
const claimingId = ref(null)

// 券卡片说明文案：区分「库存抢光」「已达个人上限」「还可领 N 张」
function couponNote(c) {
  const scopeTip = c.scope === 'PRODUCT' ? '限指定商品' : c.scope === 'CATEGORY' ? '限指定分类' : ''
  const prefix = scopeTip ? `【${scopeTip}】` : ''
  if (c.levelLocked) return `${prefix}升级${levelName(c.memberLevelId)}后可领`
  const soldOut = c.totalCount > 0 && c.totalCount - (c.claimedCount || 0) <= 0
  if (soldOut) return `${prefix}今日已领完`
  if ((c.claimedByMe || 0) >= c.perLimit) return `${prefix}已领 ${c.claimedByMe}/${c.perLimit} 张`
  return `${prefix}还可领 ${c.claimableLeft} 张 · 库存 ${c.totalCount <= 0 ? '充足' : c.totalCount - (c.claimedCount || 0)} 张`
}

// 会员等级名（券专属标签）
function levelName(id) {
  return { 2: '银卡', 3: '金卡' }[Number(id)] || '会员'
}

async function loadCoupons() {
  couponLoading.value = true
  try {
    const [c1, c2] = await Promise.all([couponClaimable(), myCoupons('UNUSED')])
    claimable.value = c1.data || []
    myUnused.value = c2.data || []
  } catch (e) {
    claimable.value = []
    myUnused.value = []
  } finally {
    couponLoading.value = false
  }
}

async function onClaim(c) {
  claimingId.value = c.id
  try {
    await couponClaim(c.id)
    ElMessage.success('领取成功')
    await loadCoupons()
  } catch (e) {
    // 错误由拦截器提示
  } finally {
    claimingId.value = null
  }
}

function couponFace(c) {
  if (c.type === 'DISCOUNT') {
    return (Number(c.discountRate || 1) * 10).toFixed(1).replace(/\.0$/, '') + '折'
  }
  return '¥' + Number(c.amount || 0).toFixed(0)
}
function couponCond(c) {
  const scopeTip = c.scope === 'PRODUCT' ? '限指定商品' : c.scope === 'CATEGORY' ? '限指定分类' : ''
  const prefix = scopeTip ? `【${scopeTip}】` : ''
  if (c.type === 'DISCOUNT') {
    return Number(c.discountCap || 0) > 0 ? `${prefix}最高减¥${Number(c.discountCap).toFixed(0)}` : `${prefix}无门槛`
  }
  return `${prefix}满¥${Number(c.threshold || 0).toFixed(0)}可用`
}

// ===== 收货地址管理 =====
const addresses = ref([])
const addressLoading = ref(false)
const addressDialogVisible = ref(false)
const savingAddress = ref(false)
const editingAddressId = ref(null)
const addressFormRef = ref(null)
const addressForm = reactive({
  receiver: '',
  phone: '',
  province: '',
  city: '',
  district: '',
  detail: '',
  inColdZone: 0,
  isDefault: 0,
  latitude: '',
  longitude: ''
})
const addressRules = {
  receiver: [{ required: true, message: '请填写收货人', trigger: 'blur' }],
  phone: [{ required: true, message: '请填写电话', trigger: 'blur' }],
  detail: [{ required: true, message: '请填写详细地址', trigger: 'blur' }]
}

function fullAddress(addr) {
  return [addr.province, addr.city, addr.district, addr.detail].filter(Boolean).join(' ')
}

async function loadAddresses() {
  addressLoading.value = true
  try {
    const res = await addressList()
    addresses.value = res.data || []
  } catch (e) {
    addresses.value = []
  } finally {
    addressLoading.value = false
  }
}

function onAddAddress() {
  editingAddressId.value = null
  Object.assign(addressForm, {
    receiver: '',
    phone: '',
    province: '',
    city: '',
    district: '',
    detail: '',
    inColdZone: 0,
    // 首个地址自动勾选默认
    isDefault: addresses.value.length ? 0 : 1,
    latitude: '',
    longitude: ''
  })
  addressDialogVisible.value = true
}

function onEditAddress(addr) {
  editingAddressId.value = addr.id
  Object.assign(addressForm, {
    receiver: addr.receiver,
    phone: addr.phone,
    province: addr.province || '',
    city: addr.city || '',
    district: addr.district || '',
    detail: addr.detail,
    inColdZone: addr.inColdZone || 0,
    isDefault: addr.isDefault || 0,
    latitude: addr.latitude == null ? '' : String(addr.latitude),
    longitude: addr.longitude == null ? '' : String(addr.longitude)
  })
  addressDialogVisible.value = true
}

async function onSaveAddress() {
  if (!addressFormRef.value) return
  try {
    await addressFormRef.value.validate()
  } catch {
    // 必填项缺失：Element Plus 已把红字标在字段上，这里只需保持弹窗打开
    return
  }
  // 坐标留空时不下发空串：后端按 BigDecimal 解析，空串会撞类型校验
  const payload = {
    ...addressForm,
    latitude: addressForm.latitude === '' ? undefined : Number(addressForm.latitude),
    longitude: addressForm.longitude === '' ? undefined : Number(addressForm.longitude)
  }
  if (payload.latitude !== undefined && Number.isNaN(payload.latitude)) {
    ElMessage.warning('纬度需填数字，如 30.6586')
    return
  }
  if (payload.longitude !== undefined && Number.isNaN(payload.longitude)) {
    ElMessage.warning('经度需填数字，如 104.0650')
    return
  }
  savingAddress.value = true
  try {
    if (editingAddressId.value) {
      await addressUpdate(editingAddressId.value, payload)
    } else {
      await addressAdd(payload)
    }
    ElMessage.success('地址已保存')
    addressDialogVisible.value = false
    await loadAddresses()
    // 从秒杀/预售跳来添加地址：保存后自动返回活动页，方便继续下单
    if (route.query.addAddress === '1' && route.query.from) {
      const back = String(route.query.from)
      router.replace({ path: '/profile', query: {} })
      if (isSafeInternalPath(back)) {
        ElMessage.success('即将返回活动页继续下单')
        setTimeout(() => router.push(back), 600)
      }
    }
  } finally {
    savingAddress.value = false
  }
}

async function onSetDefault(addr) {
  try {
    await addressSetDefault(addr.id)
  } catch {
    return // 失败文案已由请求拦截器弹出
  }
  ElMessage.success('已设为默认地址')
  await loadAddresses()
}

async function onRemoveAddress(addr) {
  try {
    await ElMessageBox.confirm(`确认删除收货地址「${addr.receiver} ${maskPhone(addr.phone)}」？`, '提示', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await addressRemove(addr.id)
  } catch {
    return // 点「取消」以 reject 结束属正常分支；接口失败文案已由请求拦截器弹出
  }
  ElMessage.success('已删除')
  await loadAddresses()
}

/** 秒杀/预售「去添加」跳入：滚动到地址卡并自动打开新增弹窗 */
async function handleAddressIntent() {
  if (route.query.addAddress !== '1') return
  await nextTick()
  document.querySelector('.addr-section')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  onAddAddress()
}

onMounted(() => {
  if (userStore.isLoggedIn) {
    loadAddresses()
    loadMember()
    loadCoupons()
    handleAddressIntent()
  }
})

// ===== 修改密码（验证码） =====
const changeForm = reactive({ code: '', newPassword: '' })
const changing = ref(false)
const changeCountdown = ref(0)
let changeTimer = null

async function sendChangeCode() {
  const phone = userStore.userInfo?.phone
  if (!phone) {
    ElMessage.warning('当前账号未绑定手机号，无法发送验证码')
    return
  }
  try {
    const res = await smsSend({ phone, scene: 'CHANGE' })
    ElMessage.success(`验证码已发送（演示）：${res.data.code}`)
    changeCountdown.value = 60
    clearInterval(changeTimer)
    changeTimer = setInterval(() => {
      changeCountdown.value -= 1
      if (changeCountdown.value <= 0) clearInterval(changeTimer)
    }, 1000)
  } catch (e) {
    // 错误由拦截器统一提示
  }
}

async function onChangePassword() {
  if (!changeForm.code) {
    ElMessage.warning('请输入验证码')
    return
  }
  if (!changeForm.newPassword || changeForm.newPassword.length < 6 || changeForm.newPassword.length > 20) {
    ElMessage.warning('新密码长度需为 6-20 位')
    return
  }
  changing.value = true
  try {
    await smsChange({ code: changeForm.code, newPassword: changeForm.newPassword })
    ElMessage.success('密码已修改，请重新登录')
    // 服务端已吊销全部旧令牌（含当前会话），仅需清理本地登录态
    userStore.clearLocal()
    router.push('/login')
  } finally {
    changing.value = false
  }
}

// ===== 绑定/更换手机号 =====
const bindDialogVisible = ref(false)
const binding = ref(false)
const bindCountdown = ref(0)
let bindTimer = null
const bindForm = reactive({ phone: '', code: '' })
const bindTitle = computed(() => (userStore.userInfo?.phone ? '更换手机号' : '绑定手机号'))

function openBindDialog() {
  bindForm.phone = ''
  bindForm.code = ''
  bindDialogVisible.value = true
}

function startBindCountdown() {
  bindCountdown.value = 60
  clearInterval(bindTimer)
  bindTimer = setInterval(() => {
    bindCountdown.value -= 1
    if (bindCountdown.value <= 0) clearInterval(bindTimer)
  }, 1000)
}

async function sendBindCode() {
  if (!/^1[3-9]\d{9}$/.test(bindForm.phone)) {
    ElMessage.warning('请输入正确的 11 位手机号')
    return
  }
  try {
    const res = await smsSend({ phone: bindForm.phone, scene: 'BIND' })
    ElMessage.success(`验证码已发送（演示）：${res.data.code}`)
    startBindCountdown()
  } catch (e) {
    // 错误由拦截器统一提示
  }
}

async function onBindPhone() {
  if (!/^1[3-9]\d{9}$/.test(bindForm.phone)) {
    ElMessage.warning('请输入正确的 11 位手机号')
    return
  }
  if (!bindForm.code) {
    ElMessage.warning('请输入验证码')
    return
  }
  binding.value = true
  try {
    await bindPhone({ phone: bindForm.phone, code: bindForm.code })
    ElMessage.success('手机号绑定成功')
    bindDialogVisible.value = false
    // 刷新本地用户信息（含新手机号）
    await userStore.loadProfile()
  } finally {
    binding.value = false
  }
}

async function onLogout() {
  await ElMessageBox.confirm('确认退出登录？', '提示', {
    type: 'warning',
    confirmButtonText: '退出',
    cancelButtonText: '取消'
  })
  await userStore.logout()
  router.push('/login')
}

/**
 * 注销账号（P3-4，个保法「删除权」）：密码二次确认，后端还会校验无进行中订单。
 * 成功后账号不可恢复——手机号释放、用户名匿名化、积分清零、全部令牌吊销。
 */
async function onDeactivate() {
  const { value } = await ElMessageBox.prompt(
    '注销后不可恢复：手机号将被释放、用户名匿名化、积分清零；交易凭证按法定年限匿名保留。\n请输入登录密码确认；验证码登录且未设置过密码的账号，可点击上方「登录密码」的获取验证码，将收到的验证码填入此处。',
    '注销账号',
    {
      confirmButtonText: '确认注销',
      cancelButtonText: '取消',
      inputType: 'password',
      inputPlaceholder: '请输入登录密码或短信验证码',
      type: 'warning'
    }
  ).catch(() => ({ value: null }))
  if (!value) return
  await deactivateAccount({ password: value })
  ElMessage.success('账号已注销，感谢你的使用')
  await userStore.logout().catch(() => {})
  router.push('/login')
}
</script>

<style scoped>
.profile-card {
  margin-bottom: 16px;
}

/* 卡片间距 */
.profile-page :deep(.el-card) + :deep(.el-card) {
  margin-top: 16px;
}

.profile-head {
  display: flex;
  align-items: center;
  gap: 16px;
}
.profile-head :deep(.el-avatar) {
  background: linear-gradient(135deg, var(--green-mid), var(--el-color-primary-dark-2));
  font-size: var(--fs-2xl);
  font-weight: 600;
}

.profile-name {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text-1);
  display: flex;
  align-items: center;
  gap: 8px;
}

.profile-sub {
  margin-top: 6px;
  font-size: var(--fs-sm);
  color: var(--text-4);
}

.section-title {
  margin: 0 0 16px;
  font-size: 15px;
  font-weight: 700;
  color: var(--text-1);
  display: flex;
  align-items: center;
  gap: 8px;
}
.section-title::before {
  content: "";
  width: 3px;
  height: 14px;
  border-radius: 2px;
  background: var(--brand-green);
}

.entry-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(110px, 1fr));
  gap: 12px;
}

.entry-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 18px 8px 16px;
  border-radius: var(--radius-md);
  background: linear-gradient(180deg, var(--bg-card), var(--green-tint-soft));
  border: 1px solid var(--border-2);
  cursor: pointer;
  transition: all 0.22s cubic-bezier(0.22, 0.61, 0.36, 1);
}

.entry-item:hover {
  background: var(--bg-card);
  border-color: var(--mint-border);
  transform: translateY(-2px);
  box-shadow: var(--shadow-hover);
}

.entry-icon {
  width: 42px;
  height: 42px;
  border-radius: var(--radius-md);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--bg-card);
  color: var(--brand-green);
  box-shadow: inset 0 0 0 1px var(--border-2);
  transition: all var(--transition-base);
}
.entry-item:hover .entry-icon {
  background: linear-gradient(135deg, var(--green-mid), var(--brand-green-deep));
  color: var(--text-invert);
  box-shadow: var(--shadow-brand);
}

.entry-label {
  font-size: var(--fs-sm);
  color: var(--text-2);
  font-weight: 500;
}

.account-actions {
  display: flex;
  gap: 12px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
}

.section-head .section-title {
  margin: 0;
}

.region-row {
  display: flex;
  gap: 8px;
}

.addr-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border-1);
  border-radius: 8px;
  margin-bottom: 10px;
  transition: border-color var(--transition-fast);
}

.addr-item.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.addr-receiver {
  font-weight: 600;
  color: var(--text-1);
  margin-right: 8px;
}

.addr-phone {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin-right: 8px;
}

.addr-detail {
  margin-top: 4px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.addr-actions {
  flex-shrink: 0;
}

.change-phone {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin: 0 0 12px;
}

.bind-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.bind-phone {
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.bind-hint {
  font-size: 12px;
  color: var(--text-4);
  margin: 10px 0 0;
}

.bind-row + .bind-hint {
  margin-top: 8px;
}

.dialog-code-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.addr-geo-row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.addr-geo-hint {
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-4);
  margin: 6px 0 0;
}

.addr-geo-tag {
  font-size: 12px;
  color: var(--text-4);
  margin-top: 4px;
}

.change-row {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.change-row .el-button {
  flex-shrink: 0;
}

.change-pwd-input {
  margin-bottom: 12px;
}

/* ===== 会员中心 ===== */
/* ===== 会员卡（品牌深绿渐变 + 金色等级徽章） ===== */
.member-card {
  position: relative;
  overflow: hidden;
  display: flex;
  align-items: center;
  gap: 28px;
  flex-wrap: wrap;
  padding: 22px 24px;
  margin-bottom: 16px;
  border-radius: var(--radius-lg);
  color: #fff;
  background:
    radial-gradient(120% 140% at 88% -20%, rgba(74, 222, 128, 0.28), transparent 60%),
    linear-gradient(120deg, #0b6b2c 0%, var(--brand-green-deep) 52%, var(--brand-green-dark) 100%);
  box-shadow: 0 14px 30px rgba(6, 78, 59, 0.26);
}

.mc-main {
  flex: 1 1 320px;
  min-width: 0;
  position: relative;
  z-index: 1;
}

.mc-tier {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.mc-tier-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 14px;
  border-radius: var(--radius-full);
  font-size: var(--fs-sm);
  font-weight: 700;
  letter-spacing: 0.5px;
  color: #4a2c00;
  background: linear-gradient(120deg, #fde68a, #f5c451);
  box-shadow: var(--shadow-sm);
}
.mc-tier-badge::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #a16207;
}

.mc-rate {
  font-size: var(--fs-xs);
  color: #103a22;
  background: rgba(255, 255, 255, 0.86);
  border-radius: var(--radius-full);
  padding: 3px 10px;
  font-weight: 600;
}

.mc-title {
  margin: 14px 0 12px;
  font-size: var(--fs-xl);
  font-weight: 700;
  letter-spacing: 0.5px;
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.mc-brand {
  font-size: 10px;
  letter-spacing: 3px;
  color: rgba(255, 255, 255, 0.5);
  font-weight: 500;
}

.mc-progress {
  max-width: 460px;
}
.mc-bar {
  height: 6px;
  border-radius: var(--radius-full);
  background: rgba(255, 255, 255, 0.18);
  overflow: hidden;
}
.mc-bar span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--accent-lime), #fde68a);
  transition: width 0.6s var(--ease-spring);
}
.mc-tip {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  margin-top: 7px;
  font-size: 11px;
  color: rgba(255, 255, 255, 0.66);
}

/* 会员日 + 复购价值条（6b/6c） */
.mc-memberday {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 9px;
}
.md-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  color: rgba(255, 255, 255, 0.9);
}
.md-badge.today {
  background: #f59e0b;
  color: #1f2937;
}
.md-benefit {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.82);
}
.md-next {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.55);
}
.mc-repurchase {
  margin-top: 6px;
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 11px;
  color: rgba(255, 255, 255, 0.72);
}
.mc-repurchase b {
  color: #fff;
  font-weight: 600;
}

.mc-stats {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 6px;
  border-radius: var(--radius-md);
  background: rgba(255, 255, 255, 0.1);
  border: 1px solid var(--overlay-mid);
  backdrop-filter: blur(4px);
}
.mc-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  min-width: 74px;
  padding: 0 10px;
}
.mc-stat + .mc-stat {
  border-left: 1px solid var(--overlay-mid);
}
.mc-stat b {
  font-size: var(--fs-xl);
  font-weight: 700;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}
.mc-stat span {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.62);
}

/* 卡面装饰环 */
.mc-ring {
  position: absolute;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.12);
  pointer-events: none;
}
.mc-ring-1 {
  width: 220px;
  height: 220px;
  right: -60px;
  top: -90px;
}
.mc-ring-2 {
  width: 320px;
  height: 320px;
  right: -110px;
  top: -140px;
  border-style: dashed;
  opacity: 0.6;
}

/* ===== 优惠券（票券造型） ===== */
.coupon-panel :deep(.el-card__body) {
  padding-top: 18px;
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}
.coupon-count {
  font-size: var(--fs-xs);
  color: var(--text-4);
  background: var(--bg-page);
  border-radius: var(--radius-full);
  padding: 2px 10px;
}

.coupon-sub {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 4px 0 2px;
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-2);
}
.coupon-sub em {
  font-style: normal;
  font-size: 11px;
  font-weight: 600;
  color: var(--brand-green);
  background: var(--brand-green-tint);
  border-radius: var(--radius-full);
  padding: 0 7px;
  line-height: 18px;
}
.sub-dot {
  width: 6px;
  height: 6px;
  border-radius: 2px;
  background: linear-gradient(135deg, var(--green-mid), var(--brand-green-deep));
}

.coupon-empty {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin: 10px 0;
  padding: 14px;
  text-align: center;
  border: 1px dashed var(--border-1);
  border-radius: var(--radius-sm);
}

.coupon-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 12px;
  margin: 10px 0 18px;
}

.ticket {
  position: relative;
  display: flex;
  align-items: stretch;
  min-height: 84px;
  border: 1px solid var(--border-1);
  border-radius: var(--radius-sm);
  background: var(--bg-card);
  overflow: hidden;
  transition:
    transform var(--transition-fast),
    box-shadow var(--transition-fast),
    border-color var(--transition-fast);
}
.ticket:hover {
  transform: translateY(-2px);
  border-color: var(--mint-border);
  box-shadow: var(--shadow-md);
}
.ticket.exhausted {
  opacity: 0.55;
  filter: grayscale(0.4);
}
.ticket.claimed {
  opacity: 0.62;
  filter: grayscale(0.55);
}
.ticket.claimed .tk-action .el-button {
  cursor: not-allowed;
}
/* 会员专属券：卡片右上角金色角标 + 略带金调的边框 */
.ticket {
  position: relative;
}
.tk-lock {
  position: absolute;
  top: -8px;
  right: 8px;
  z-index: 1;
  padding: 1px 8px;
  border-radius: 8px;
  font-size: var(--fs-xs);
  color: #8a6100;
  background: linear-gradient(135deg, #ffe9b3, #ffd66e);
  box-shadow: var(--shadow-sm);
}
.ticket.locked {
  border: 1px dashed #d9b75c;
}

.tk-amount {
  flex: none;
  width: 96px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  padding: 12px 6px;
  background: linear-gradient(160deg, var(--amber-tint-soft), var(--accent-tint-warm));
  border-right: 1px dashed var(--accent-border-warm);
}
.ticket.mine .tk-amount {
  background: linear-gradient(160deg, var(--brand-green-tint), var(--brand-green-mint));
  border-right-color: var(--mint-border);
}
.tk-amount b {
  font-size: 22px;
  line-height: 1.1;
  font-weight: 700;
  color: var(--brand-price);
  font-variant-numeric: tabular-nums;
}
.ticket.mine .tk-amount b {
  color: var(--brand-green-deep);
}
.tk-amount span {
  font-size: 11px;
  color: var(--brand-accent-text);
}
.ticket.mine .tk-amount span {
  color: var(--brand-green-deep);
  opacity: 0.8;
}

/* 票券齿孔：卡券上下缘的半圆缺口 */
.ticket::before,
.ticket::after {
  content: "";
  position: absolute;
  left: 96px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: var(--bg-page);
  border: 1px solid var(--border-1);
  transform: translateX(-50%);
  z-index: 1;
}
.ticket::before {
  top: -7px;
}
.ticket::after {
  bottom: -7px;
}

.tk-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 6px;
  padding: 12px 14px;
}
.tk-name {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text-1);
  line-height: 1.4;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.tk-note {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--text-4);
}

.tk-action {
  display: flex;
  align-items: center;
  padding-right: 12px;
}

.tk-flag {
  font-size: 11px;
  line-height: 16px;
  padding: 0 7px;
  border-radius: var(--radius-full);
  color: var(--brand-green-deep);
  background: var(--brand-green-mint);
  font-weight: 600;
  white-space: nowrap;
}

@media (max-width: 640px) {
  .member-card {
    padding: 18px;
    gap: 16px;
  }
  .mc-stats {
    width: 100%;
    justify-content: space-around;
  }
  .mc-stat {
    min-width: 0;
    flex: 1;
  }
  /* 窄屏下成长值提示改为纵向排列：升级引导句拿满卡片宽度，避免在窄列里生硬折行 */
  .mc-tip {
    flex-direction: column;
    gap: 2px;
  }
  .coupon-grid {
    grid-template-columns: 1fr;
  }
  /* 个人中心行内小按钮是移动端主操作：size=small 实测仅 24px 高，补足到 32px 热区 */
  .el-button--small {
    min-height: 32px;
    padding: 8px 12px;
  }
}
</style>
