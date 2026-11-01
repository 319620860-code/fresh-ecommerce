<template>
  <div class="rw">
    <!-- 未登录 / 非骑手账号：内嵌登录，避免把骑手赶去消费者登录页 -->
    <section v-if="!ready" class="rw-login">
      <div class="rw-brand">
        <el-icon :size="30"><Van /></el-icon>
        <div>
          <h1>骑手工作台</h1>
          <p>接单 · 取货 · 送达 · 位置上报</p>
        </div>
      </div>
      <el-form class="rw-form" label-position="top" @submit.prevent>
        <el-form-item label="骑手账号">
          <el-input v-model="form.username" placeholder="如 rider01" clearable />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" show-password placeholder="初始密码 123456"
            @keyup.enter="doLogin" />
        </el-form-item>
        <el-button type="primary" class="rw-btn" :loading="logging" @click="doLogin">登录</el-button>
        <p class="rw-hint">演示环境已播种 rider01…rider05；账号未关联运力记录时会提示联系管理员开通。</p>
      </el-form>
    </section>

    <section v-else class="rw-main">
      <header class="rw-head">
        <div class="rw-who">
          <el-avatar :size="38">{{ (me.name || '骑')[0] }}</el-avatar>
          <div>
            <strong>{{ me.name }}</strong>
            <span class="rw-meta">在途 {{ me.activeOrders }} / 上限 {{ me.maxLoad }} · 半径 {{ me.serviceRadiusKm }} km</span>
          </div>
        </div>
        <div class="rw-actions">
          <!-- 只给一个文案并随状态取值：el-switch 的 active/inactive 两个 label 会同时渲染，
               在线时旁边还挂着「已下线」，读的人会当成骑手掉线 -->
          <el-switch v-model="online" :loading="statusLoading" :active-text="online ? '上线接单' : '已下线'"
            @change="toggleOnline" />
          <el-button size="small" text :loading="locating" @click="reportLocation">上报位置</el-button>
          <el-button size="small" text @click="logout">退出</el-button>
        </div>
      </header>

      <el-alert v-if="me.status === 'OFFLINE'" class="rw-alert" type="warning" :closable="false" show-icon
        title="当前未上线，不参与派单；上线后新订单才会挂到你名下" />
      <el-alert v-else-if="me.headroom <= 0" class="rw-alert" type="info" :closable="false" show-icon
        :title="`已达并单上限（${me.maxLoad} 单），完成一单后才会继续派单`" />

      <el-tabs v-model="tab" class="rw-tabs">
        <el-tab-pane :label="`待取货 (${tasks.todo.length})`" name="todo" />
        <el-tab-pane :label="`配送中 (${tasks.doing.length})`" name="doing" />
        <el-tab-pane :label="`待确认 (${tasks.done.length})`" name="done" />
      </el-tabs>

      <div v-loading="loading" class="rw-list">
        <el-empty v-if="!current.length" description="这个分组暂时没有任务" />
        <article v-for="o in current" :key="o.orderNo" class="rw-card">
          <div class="rw-card-top">
            <span class="rw-no">{{ o.orderNo }}</span>
            <el-tag size="small" :type="o.deliveryMode === 'HALF_HOUR' ? 'danger' : 'info'" effect="light">
              {{ o.deliveryMode === 'HALF_HOUR' ? '半小时达' : o.deliveryType === 'COLD_CHAIN' ? '冷链' : '标准配送' }}
            </el-tag>
            <span class="rw-amount">¥{{ Number(o.payAmount || 0).toFixed(2) }}</span>
          </div>
          <div class="rw-line">
            <el-icon><User /></el-icon>{{ o.receiverName }} · {{ o.receiverPhone }}
          </div>
          <div class="rw-line">
            <el-icon><Location /></el-icon>{{ o.receiverAddress }}
            <span v-if="o.deliveryDistanceKm" class="rw-dist">约 {{ Number(o.deliveryDistanceKm).toFixed(1) }} km</span>
          </div>
          <div class="rw-line rw-muted">
            承诺送达 {{ o.expectedArrivalTime || '—' }}
            <template v-if="o.etaMinutes"> · 预计 {{ o.etaMinutes }} 分钟</template>
          </div>
          <footer class="rw-card-foot">
            <el-button v-if="tab === 'todo' && !accepted(o.orderNo)" size="small"
              :loading="busy === o.orderNo" @click="act(o, 'accept')">接单</el-button>
            <el-tag v-else-if="tab === 'todo'" size="small" type="success" effect="plain">已接单</el-tag>
            <el-button v-if="tab === 'todo'" type="primary" size="small" :loading="busy === o.orderNo"
              @click="act(o, 'pickup')">取货出发</el-button>
            <el-button v-if="tab === 'doing'" type="success" size="small" :loading="busy === o.orderNo"
              @click="act(o, 'deliver')">确认送达</el-button>
            <span v-if="tab === 'done'" class="rw-muted">等待用户确认收货</span>
          </footer>
        </article>
      </div>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Location, User, Van } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import {
  riderProfile, riderSetStatus, riderOrders, riderAccept, riderPickup, riderDeliver, riderLocation
} from '@/api/rider'

const router = useRouter()
const userStore = useUserStore()
const ready = computed(() => userStore.isLoggedIn && userStore.role === 'RIDER')

const form = reactive({ username: '', password: '' })
const logging = ref(false)
const loading = ref(false)
const locating = ref(false)
const statusLoading = ref(false)
const busy = ref('')
const tab = ref('todo')
const me = reactive({ name: '', status: 'IDLE', maxLoad: 3, activeOrders: 0, headroom: 3, serviceRadiusKm: 3 })
const tasks = reactive({ todo: [], doing: [], done: [] })
const acceptedSet = ref(new Set())
const online = ref(true)

const current = computed(() => tasks[tab.value] || [])

async function doLogin() {
  if (!form.username || !form.password) {
    ElMessage.warning('请填写账号与密码')
    return
  }
  logging.value = true
  try {
    await userStore.login({ username: form.username, password: form.password })
    if (userStore.role !== 'RIDER') {
      await userStore.logout()
      ElMessage.error('该账号不是骑手账号，请用 rider01 这类骑手账号登录')
      return
    }
    await refresh()
  } catch (e) {
    // 错误由请求层统一提示
  } finally {
    logging.value = false
  }
}

async function refresh() {
  loading.value = true
  try {
    const [p, o] = await Promise.all([riderProfile(), riderOrders()])
    Object.assign(me, p.data || {})
    tasks.todo = o.data?.todo || []
    tasks.doing = o.data?.doing || []
    tasks.done = o.data?.done || []
    online.value = me.status !== 'OFFLINE'
    // 已留痕「骑手已接单」的订单不再显示接单按钮
    acceptedSet.value = new Set([...tasks.todo, ...tasks.doing, ...tasks.done]
      .filter((x) => x.accepted).map((x) => x.orderNo))
  } catch (e) {
    // 忽略：请求层已提示
  } finally {
    loading.value = false
  }
}

function accepted(orderNo) {
  return acceptedSet.value.has(orderNo)
}

async function act(order, kind) {
  busy.value = order.orderNo
  try {
    if (kind === 'accept') {
      await riderAccept(order.orderNo)
      order.accepted = true
      acceptedSet.value = new Set([...acceptedSet.value, order.orderNo])
      ElMessage.success('已接单，请前往门店取货')
    } else if (kind === 'pickup') {
      await riderPickup(order.orderNo)
      ElMessage.success('已取货出发，订单进入配送中')
      await refresh()
    } else {
      await riderDeliver(order.orderNo)
      ElMessage.success('已送达，等待用户确认收货')
      await refresh()
    }
  } catch (e) {
    // 冷链超温、退款在审等拦截由请求层提示原文，骑手据此联系商家
  } finally {
    busy.value = ''
  }
}

async function toggleOnline(val) {
  statusLoading.value = true
  try {
    const res = await riderSetStatus(val ? 'IDLE' : 'OFFLINE')
    me.status = res.data?.status || (val ? 'IDLE' : 'OFFLINE')
    ElMessage.success(res.data?.message || '状态已更新')
  } catch (e) {
    online.value = !val // 失败回滚开关（如名下仍有在途单不许下线）
  } finally {
    statusLoading.value = false
  }
}

async function reportLocation() {
  locating.value = true
  try {
    const pos = await new Promise((resolve, reject) => {
      if (!navigator.geolocation) return reject(new Error('当前浏览器不支持定位'))
      navigator.geolocation.getCurrentPosition(
        (p) => resolve({ lat: p.coords.latitude, lng: p.coords.longitude }),
        () => reject(new Error('定位被拒绝，可改用浏览器地址栏授权后重试')),
        { timeout: 8000 }
      )
    })
    await riderLocation(Number(pos.lat.toFixed(6)), Number(pos.lng.toFixed(6)))
    ElMessage.success('位置已上报，将参与下一次就近派单')
    await refresh()
  } catch (e) {
    ElMessage.warning(e?.message || '位置上报失败')
  } finally {
    locating.value = false
  }
}

async function logout() {
  await userStore.logout()
  ElMessage.success('已退出骑手端')
}

onMounted(() => {
  if (ready.value) refresh()
})
</script>

<style scoped>
.rw {
  min-height: 100vh;
  background: var(--bg-page, #f5f7f5);
  padding: 16px;
  display: flex;
  justify-content: center;
}
.rw-login,
.rw-main {
  width: 100%;
  max-width: 520px;
}
.rw-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 24px 0 16px;
  color: var(--el-color-primary);
}
.rw-brand h1 {
  margin: 0;
  font-size: 20px;
  color: var(--text-1, #1f2d24);
}
.rw-brand p {
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--text-3, #6b7c70);
}
.rw-form {
  background: #fff;
  border-radius: 14px;
  padding: 18px 16px 14px;
  box-shadow: 0 6px 20px rgba(16, 24, 20, 0.06);
}
.rw-btn {
  width: 100%;
}
.rw-hint {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--text-4, #9aa8a0);
}
.rw-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  background: #fff;
  border-radius: 14px;
  padding: 12px 14px;
  box-shadow: 0 6px 20px rgba(16, 24, 20, 0.06);
}
.rw-who {
  display: flex;
  align-items: center;
  gap: 10px;
}
.rw-meta {
  display: block;
  font-size: 12px;
  white-space: nowrap;
  color: var(--text-3, #6b7c70);
}
.rw-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.rw-alert {
  margin-top: 10px;
}
.rw-tabs {
  margin-top: 12px;
}
.rw-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 220px;
}
.rw-card {
  background: #fff;
  border-radius: 12px;
  padding: 12px 14px;
  box-shadow: 0 4px 14px rgba(16, 24, 20, 0.05);
}
.rw-card-top {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.rw-no {
  font-weight: 600;
  font-size: 13px;
}
.rw-amount {
  margin-left: auto;
  color: var(--brand-price, #e6432b);
  font-weight: 700;
}
.rw-line {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--text-2, #3d4d44);
  margin-top: 4px;
}
.rw-dist {
  color: var(--text-4, #9aa8a0);
  font-size: 12px;
}
.rw-muted {
  color: var(--text-4, #9aa8a0);
  font-size: 12px;
}
.rw-card-foot {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}
</style>
