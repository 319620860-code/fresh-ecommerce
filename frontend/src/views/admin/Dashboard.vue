<template>
  <div class="admin-dashboard">
    <el-alert
      v-if="loadFailed"
      type="error"
      show-icon
      :closable="false"
      title="平台数据加载失败，请刷新重试"
      style="margin-bottom: 16px"
    />
    <template v-else>
    <el-row :gutter="16">
      <el-col :span="6"
        ><el-card shadow="hover" class="stat-card">
          <div class="stat-icon"><el-icon :size="22"><User /></el-icon></div>
          <div class="stat-body">
            <div class="stat-label">平台用户</div>
            <div class="stat-value">{{ ov.totalUsers || 0 }}</div>
          </div>
        </el-card></el-col
      >
      <el-col :span="6"
        ><el-card shadow="hover" class="stat-card warn">
          <div class="stat-icon"><el-icon :size="22"><Shop /></el-icon></div>
          <div class="stat-body">
            <div class="stat-label">商家总数</div>
            <div class="stat-value">
              {{ ov.totalMerchants || 0 }}<span class="stat-sub">/ 待审 {{ ov.pendingMerchants || 0 }}</span>
            </div>
          </div>
        </el-card></el-col
      >
      <el-col :span="6"
        ><el-card shadow="hover" class="stat-card">
          <div class="stat-icon"><el-icon :size="22"><Goods /></el-icon></div>
          <div class="stat-body">
            <div class="stat-label">在售商品</div>
            <div class="stat-value">{{ ov.totalProducts || 0 }}</div>
          </div>
        </el-card></el-col
      >
      <el-col :span="6"
        ><el-card shadow="hover" class="stat-card">
          <div class="stat-icon"><el-icon :size="22"><Tickets /></el-icon></div>
          <div class="stat-body">
            <div class="stat-label">累计订单</div>
            <div class="stat-value">{{ ov.totalOrders || 0 }}</div>
          </div>
        </el-card></el-col
      >
    </el-row>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="12"
        ><el-card shadow="hover" class="stat-card money">
          <div class="stat-icon"><el-icon :size="22"><Wallet /></el-icon></div>
          <div class="stat-body">
            <div class="stat-label">累计销售额(元)</div>
            <div class="stat-value money tabular-nums">{{ formatMoney(ov.totalSales) }}</div>
          </div>
        </el-card></el-col
      >
      <el-col :span="12"
        ><el-card shadow="hover" class="stat-card money">
          <div class="stat-icon"><el-icon :size="22"><Coin /></el-icon></div>
          <div class="stat-body">
            <div class="stat-label">今日销售额(元) · 今日订单</div>
            <div class="stat-value money tabular-nums">
              {{ formatMoney(ov.todaySales) }} <span class="stat-sub">/ {{ ov.todayOrders || 0 }} 单</span>
            </div>
          </div>
        </el-card></el-col
      >
    </el-row>
    </template>

    <el-card shadow="never" style="margin-top: 16px" header="快捷入口">
      <el-button type="primary" @click="$router.push('/admin/users')">用户管理</el-button>
      <el-button type="warning" @click="$router.push('/admin/merchants')">
        商家审核<span v-if="ov.pendingMerchants" class="badge">{{ ov.pendingMerchants }}</span>
      </el-button>
    </el-card>
  </div>
</template>

<script setup>
import { reactive, ref, onMounted } from 'vue'
import { User, Shop, Goods, Tickets, Wallet, Coin } from '@element-plus/icons-vue'
import { adminOverview } from '@/api/admin'

const ov = reactive({
  totalUsers: 0,
  totalMerchants: 0,
  approvedMerchants: 0,
  pendingMerchants: 0,
  totalProducts: 0,
  totalOrders: 0,
  totalSales: 0,
  todayOrders: 0,
  todaySales: 0
})

function formatMoney(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

const loadFailed = ref(false)

onMounted(async () => {
  try {
    const res = await adminOverview()
    Object.assign(ov, res.data)
  } catch (e) {
    console.warn('[admin/Dashboard] 平台概览加载失败', e)
    loadFailed.value = true
  }
})
</script>

<style scoped>
.stat-card :deep(.el-card__body) {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 20px 22px;
}
.stat-icon {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex: none;
  background: var(--brand-green-tint);
  color: var(--brand-green);
}
.stat-card.money .stat-icon {
  background: var(--accent-tint-warm);
  color: var(--brand-accent-deep);
}
.stat-card.warn .stat-icon {
  background: var(--amber-tint-deep);
  color: var(--brand-accent-text);
}
.stat-body {
  min-width: 0;
}
.stat-label {
  color: var(--text-4);
  font-size: var(--fs-sm);
  margin-bottom: 4px;
}
.stat-value {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--brand-green);
  line-height: 1.2;
}
.stat-value.money {
  color: var(--brand-accent-deep);
}
.stat-value .stat-sub {
  font-size: var(--fs-sm);
  color: var(--text-4);
  font-weight: 400;
  margin-left: 4px;
}
.badge {
  display: inline-block;
  min-width: 18px;
  height: 18px;
  line-height: 18px;
  background: var(--brand-accent-deep);
  color: var(--text-invert);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  margin-left: 6px;
}
</style>
