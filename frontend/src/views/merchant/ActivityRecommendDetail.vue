<template>
  <div class="rec-detail" v-loading="loading">
    <div class="detail-head">
      <el-button link type="primary" @click="back">
        <el-icon><ArrowLeft /></el-icon> 返回推荐列表
      </el-button>
    </div>

    <template v-if="item">
      <div class="detail-card" :class="type === 'SECKILL' ? 'is-seckill' : 'is-presale'">
        <span class="type-ribbon">{{ type === 'SECKILL' ? '秒杀' : '预售' }}</span>

        <div class="detail-top">
          <div class="detail-thumb">
            <LazyImg v-if="isImageRef(item.productImage)" :src="item.productImage" class="thumb-img" />
            <span v-else class="prod-emoji">{{ item.productImage || '📦' }}</span>
          </div>
          <div class="detail-meta">
            <h3 class="detail-name">{{ item.productName }}</h3>
            <div class="detail-tags">
              <el-tag size="small" :type="urgencyType(item.urgency)">{{ urgencyText(item.urgency) }}</el-tag>
              <span class="detail-score">推荐强度 {{ item.score }}</span>
            </div>
            <div class="price-line">
              <span class="price-now">¥{{ fmt2(type === 'SECKILL' ? item.suggestSeckillPrice : item.suggestPresalePrice) }}</span>
              <span class="price-was">¥{{ fmt2(item.inputs?.price) }}</span>
              <el-tag size="small" :type="type === 'SECKILL' ? 'danger' : 'warning'" effect="dark">{{ rateText(item.suggestRate) }} 折</el-tag>
            </div>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><DataAnalysis /></el-icon> 计算依据（输入数据快照）</div>
          <div class="metrics-grid">
            <div class="metric"><span class="mk">当前库存</span><span class="mv">{{ item.inputs?.stock }}</span></div>
            <div class="metric"><span class="mk">库存预警阈值</span><span class="mv">{{ item.inputs?.alertThreshold }}</span></div>
            <div class="metric"><span class="mk">近 14 天日均销</span><span class="mv">{{ item.inputs?.avgDaily }}</span></div>
            <div class="metric"><span class="mk">预计可售</span><span class="mv">{{ item.inputs?.daysToStockout }} 天</span></div>
            <div class="metric"><span class="mk">距到期</span><span class="mv">{{ item.inputs?.daysToExpiry }} 天</span></div>
            <div class="metric"><span class="mk">窗口预测需求</span><span class="mv">{{ item.inputs?.forecastDemand }}</span></div>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><InfoFilled /></el-icon> 推荐理由</div>
          <div class="rec-reasons">
            <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><Setting /></el-icon> 活动配置（可调整后采纳）</div>
          <el-form label-width="76px" class="detail-form">
            <el-form-item label="标题">
              <el-input v-model="edit.title" placeholder="活动标题" />
            </el-form-item>
            <el-row :gutter="16">
              <el-col :xs="24" :sm="8">
                <el-form-item :label="type === 'SECKILL' ? '秒杀价' : '预售价'">
                  <el-input-number v-model="edit.price" :min="0.01" :precision="2" :step="1" controls-position="right" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :xs="24" :sm="8">
                <el-form-item label="活动库存">
                  <el-input-number v-model="edit.stock" :min="1" :step="5" controls-position="right" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :xs="24" :sm="8">
                <el-form-item label="每人限购">
                  <el-input-number v-model="edit.limitPerUser" :min="1" :max="10" controls-position="right" style="width: 100%" />
                </el-form-item>
              </el-col>
            </el-row>
            <el-row :gutter="16">
              <el-col :xs="24" :sm="8">
                <el-form-item :label="type === 'SECKILL' ? '开始' : '开订'">
                  <el-date-picker v-model="edit.start" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :xs="24" :sm="8">
                <el-form-item :label="type === 'SECKILL' ? '结束' : '截单'">
                  <el-date-picker v-model="edit.end" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col v-if="type === 'PRESALE'" :xs="24" :sm="8">
                <el-form-item label="发货">
                  <el-date-picker v-model="edit.delivery" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
                </el-form-item>
              </el-col>
            </el-row>
          </el-form>
        </div>

        <div class="detail-actions">
          <el-button @click="back">取消</el-button>
          <el-button type="primary" :loading="adopting" @click="adopt">
            <el-icon><Check /></el-icon> 采纳并上架
          </el-button>
        </div>
      </div>
    </template>

    <el-empty v-else-if="!loading" description="未找到对应推荐（可能已失效或数据已更新）">
      <el-button type="primary" @click="back">返回推荐列表</el-button>
    </el-empty>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import LazyImg from '@/components/LazyImg.vue'
import { isImageRef } from '@/utils/productImage'
import { activityRecommendations, createActivity } from '@/api/merchantActivity'

const route = useRoute()
const router = useRouter()

const type = computed(() => (route.query.type === 'PRESALE' ? 'PRESALE' : 'SECKILL'))
const productId = computed(() => Number(route.query.productId))
const item = ref(null)
const loading = ref(false)
const adopting = ref(false)
const edit = reactive({ title: '', price: 0, stock: 1, limitPerUser: 1, start: '', end: '', delivery: '' })

function attachEdit(it) {
  edit.title = it.suggestTitle
  edit.price = type.value === 'SECKILL' ? it.suggestSeckillPrice : it.suggestPresalePrice
  edit.stock = it.suggestStock
  edit.limitPerUser = it.limitPerUser
  edit.start = it.startTime
  edit.end = it.endTime
  edit.delivery = it.deliveryTime || ''
}

async function load() {
  loading.value = true
  try {
    const r = await activityRecommendations()
    const list = type.value === 'PRESALE' ? r.data.presale || [] : r.data.seckill || []
    const found = list.find((x) => Number(x.productId) === productId.value)
    item.value = found || null
    if (found) attachEdit(found)
  } finally {
    loading.value = false
  }
}

function back() {
  router.push('/merchant/activity-recommend')
}

async function adopt() {
  adopting.value = true
  try {
    const payload = {
      type: type.value,
      productId: item.value.productId,
      title: edit.title,
      price: edit.price,
      stock: edit.stock,
      limitPerUser: edit.limitPerUser,
      startTime: edit.start,
      endTime: edit.end
    }
    if (type.value === 'PRESALE') payload.deliveryTime = edit.delivery
    await createActivity(payload)
    ElMessage.success('已采纳，前台促销页将同步展示')
    router.push('/merchant/activity-mine')
  } finally {
    adopting.value = false
  }
}

function fmt2(v) {
  return Number(v || 0).toFixed(2)
}
function rateText(r) {
  return (Number(r) * 10).toFixed(1)
}
function urgencyType(u) {
  return u === 'HIGH' ? 'danger' : u === 'MEDIUM' ? 'warning' : 'info'
}
function urgencyText(u) {
  return u === 'HIGH' ? '紧急' : u === 'MEDIUM' ? '较急' : '常规'
}

onMounted(load)
</script>

<style scoped>
.detail-head {
  margin-bottom: 12px;
}
.detail-card {
  position: relative;
  border: 1px solid var(--border-1);
  border-left: 4px solid var(--border-1);
  border-radius: var(--radius-md);
  padding: 20px;
  background: var(--bg-card);
  max-width: 900px;
}
.detail-card.is-seckill {
  border-left-color: var(--brand-price);
}
.detail-card.is-presale {
  border-left-color: var(--brand-accent);
}
.type-ribbon {
  position: absolute;
  top: 0;
  right: 0;
  font-size: var(--fs-xs);
  font-weight: 700;
  color: #fff;
  padding: 3px 12px;
  border-radius: 0 var(--radius-md) 0 var(--radius-md);
}
.is-seckill .type-ribbon {
  background: var(--brand-price);
}
.is-presale .type-ribbon {
  background: var(--brand-accent);
}
.detail-top {
  display: flex;
  align-items: center;
  gap: 16px;
}
.detail-thumb {
  width: 84px;
  height: 84px;
  border-radius: var(--radius-md);
  overflow: hidden;
  background: var(--bg-hover);
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
}
.thumb-img {
  width: 100%;
  height: 100%;
}
.prod-emoji {
  font-size: 40px;
  line-height: 1;
}
.detail-meta {
  min-width: 0;
}
.detail-name {
  margin: 0 0 6px;
  font-size: var(--fs-xl);
  color: var(--text-1);
}
.detail-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.detail-score {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.price-line {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.price-now {
  font-size: var(--fs-2xl);
  font-weight: 800;
  color: var(--brand-price);
  font-variant-numeric: tabular-nums;
}
.price-was {
  font-size: var(--fs-sm);
  color: var(--text-4);
  text-decoration: line-through;
}
.detail-section {
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px dashed var(--border-1);
}
.sec-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-md);
  font-weight: 700;
  color: var(--text-1);
  margin-bottom: 12px;
}
.metrics-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 10px;
}
.metric {
  display: flex;
  flex-direction: column;
  gap: 3px;
  background: var(--bg-hover);
  border-radius: var(--radius-sm);
  padding: 10px 12px;
}
.mk {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.mv {
  font-size: var(--fs-md);
  font-weight: 700;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
.rec-reasons {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.reason-tag {
  margin: 0;
}
.detail-form {
  max-width: 760px;
}
.detail-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 22px;
}
@media (max-width: 768px) {
  .detail-top {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
