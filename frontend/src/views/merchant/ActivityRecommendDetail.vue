<template>
  <div class="rec-detail" v-loading="loading">
    <div class="detail-head">
      <el-button link type="primary" @click="back">
        <el-icon><ArrowLeft /></el-icon> 返回推荐列表
      </el-button>
    </div>

    <template v-if="item">
      <!-- 单品型（秒杀 / 预售） -->
      <div v-if="isSingle" class="detail-card" :class="type === 'SECKILL' ? 'is-seckill' : 'is-presale'">
        <span class="type-ribbon">{{ type === 'SECKILL' ? '秒杀' : '预售' }}</span>

        <div class="detail-top">
          <div class="detail-thumb">
            <LazyImg v-if="isImageRef(item.productImage)" :src="item.productImage" class="thumb-img" />
            <span v-else class="prod-emoji"><el-icon><Box /></el-icon></span>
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

      <!-- 惜食盲盒型 -->
      <div v-else-if="type === 'BLINDBOX'" class="detail-card is-blindbox">
        <span class="type-ribbon">盲盒</span>

        <div class="detail-top">
          <div class="detail-thumb">
            <LazyImg v-if="isImageRef(item.coverImage)" :src="item.coverImage" class="thumb-img" />
            <span v-else class="prod-emoji"><el-icon><Box /></el-icon></span>
          </div>
          <div class="detail-meta">
            <h3 class="detail-name">{{ item.suggestTitle }}</h3>
            <div class="detail-tags">
              <el-tag size="small" :type="urgencyType(item.urgency)">{{ urgencyText(item.urgency) }}</el-tag>
              <span class="detail-score">推荐强度 {{ item.score }}</span>
            </div>
            <div class="price-line">
              <span class="price-now">¥{{ fmt2(item.suggestPrice) }}</span>
              <span class="price-was">¥{{ fmt2(item.originalTotal) }}</span>
              <el-tag size="small" type="success" effect="dark">省 {{ item.savePercent }}%</el-tag>
            </div>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><DataAnalysis /></el-icon> 盲盒内含商品（下单前对买家隐藏）</div>
          <div class="box-items-grid">
            <div v-for="it in item.items" :key="it.productId" class="box-item-row">
              <LazyImg v-if="isImageRef(it.productImage)" :src="it.productImage" class="box-item-thumb" />
              <span v-else class="prod-emoji"><el-icon><Box /></el-icon></span>
              <span class="box-item-name">{{ it.productName }}</span>
              <span class="box-item-qty">×{{ it.quantity }}</span>
              <span class="box-item-price">¥{{ fmt2(it.price) }}</span>
            </div>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><InfoFilled /></el-icon> 推荐理由</div>
          <div class="rec-reasons">
            <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><Setting /></el-icon> 盲盒配置（可调整后生成）</div>
          <el-form label-width="76px" class="detail-form">
            <el-form-item label="盲盒名称">
              <el-input v-model="edit.title" placeholder="盲盒名称" maxlength="60" />
            </el-form-item>
            <el-row :gutter="16">
              <el-col :xs="24" :sm="12">
                <el-form-item label="盲盒价">
                  <el-input-number v-model="edit.price" :min="0.01" :precision="2" :step="1" controls-position="right" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :xs="24" :sm="12">
                <el-form-item label="盲盒份数">
                  <el-input-number v-model="edit.stock" :min="1" :max="999" :step="5" controls-position="right" style="width: 100%" />
                </el-form-item>
              </el-col>
            </el-row>
          </el-form>
        </div>

        <div class="detail-actions">
          <el-button @click="back">取消</el-button>
          <el-button type="primary" :loading="adopting" @click="adopt">
            <el-icon><Check /></el-icon> 生成惜食盲盒
          </el-button>
        </div>
      </div>

      <!-- 节气型 -->
      <div v-else-if="type === 'SOLARTERM'" class="detail-card is-solarterm">
        <span class="type-ribbon">节气</span>

        <div class="detail-top">
          <div class="detail-thumb season-thumb">
            <span class="season-badge">{{ item.seasonLabel }}</span>
          </div>
          <div class="detail-meta">
            <h3 class="detail-name">{{ item.suggestTitle }}</h3>
            <div class="detail-tags">
              <el-tag size="small" type="warning" effect="plain">{{ item.termName }} → {{ item.nextName }}</el-tag>
              <span class="detail-score">推荐强度 {{ item.score }}</span>
            </div>
            <div class="season-tip-text">{{ item.tip }}</div>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><InfoFilled /></el-icon> 推荐理由</div>
          <div class="rec-reasons">
            <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
          </div>
        </div>

        <div class="detail-section">
          <div class="sec-title"><el-icon><Goods /></el-icon> 当季时令商品（勾选后采纳为节气秒杀）</div>
          <div v-if="item.matchedProducts.length" class="season-check">
            <el-checkbox-group v-model="selectedSeasonal">
              <div v-for="p in item.matchedProducts" :key="p.productId" class="season-check-row">
                <el-checkbox :value="p.productId" border>
                  <LazyImg v-if="isImageRef(p.productImage)" :src="p.productImage" class="season-check-thumb" />
                  <span class="season-check-name">{{ p.productName }}</span>
                  <span class="season-check-price">¥{{ fmt2(p.price) }}</span>
                </el-checkbox>
              </div>
            </el-checkbox-group>
          </div>
          <el-empty v-else :description="item.reasons[item.reasons.length - 1]" :image-size="80" />
        </div>

        <div class="detail-actions">
          <el-button @click="back">取消</el-button>
          <el-button type="primary" :loading="adopting" :disabled="!item.matchedProducts.length" @click="adopt">
            <el-icon><Check /></el-icon> 采纳选中为节气秒杀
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
import { merchantBlindBoxCreate } from '@/api/blindBox'

const route = useRoute()
const router = useRouter()

const VALID = ['SECKILL', 'PRESALE', 'BLINDBOX', 'SOLARTERM']
const type = computed(() => {
  const t = String(route.query.type || 'SECKILL').toUpperCase()
  return VALID.includes(t) ? t : 'SECKILL'
})
const productId = computed(() => String(route.query.productId ?? ''))
const isSingle = computed(() => type.value === 'SECKILL' || type.value === 'PRESALE')
const item = ref(null)
const loading = ref(false)
const adopting = ref(false)
const selectedSeasonal = ref([])
const edit = reactive({ title: '', price: 0, stock: 1, limitPerUser: 1, start: '', end: '', delivery: '' })

function idField() {
  if (type.value === 'BLINDBOX') return 'key'
  if (type.value === 'SOLARTERM') return 'termName'
  return 'productId'
}

function attachEdit(it) {
  edit.title = it.suggestTitle
  if (type.value === 'BLINDBOX') {
    edit.price = it.suggestPrice
    edit.stock = it.suggestStock
  } else if (type.value === 'SECKILL') {
    edit.price = it.suggestSeckillPrice
    edit.stock = it.suggestStock
    edit.limitPerUser = it.limitPerUser
    edit.start = it.startTime
    edit.end = it.endTime
  } else if (type.value === 'PRESALE') {
    edit.price = it.suggestPresalePrice
    edit.stock = it.suggestStock
    edit.limitPerUser = it.limitPerUser
    edit.start = it.startTime
    edit.end = it.endTime
    edit.delivery = it.deliveryTime || ''
  }
}

async function load() {
  loading.value = true
  try {
    const r = await activityRecommendations()
    const field = idField()
    let list = []
    if (type.value === 'PRESALE') list = r.data.presale || []
    else if (type.value === 'BLINDBOX') list = r.data.blindBox || []
    else if (type.value === 'SOLARTERM') list = r.data.solarTerm || []
    else list = r.data.seckill || []
    const found = list.find((x) => String(x[field]) === productId.value)
    item.value = found || null
    if (found) {
      attachEdit(found)
      if (type.value === 'SOLARTERM') selectedSeasonal.value = (found.matchedProducts || []).map((p) => p.productId)
    }
  } finally {
    loading.value = false
  }
}

function back() {
  router.push('/merchant/activity-recommend')
}

function fmtTime(ms) {
  const d = new Date(ms)
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

async function adopt() {
  adopting.value = true
  try {
    if (type.value === 'BLINDBOX') {
      const payload = {
        title: edit.title,
        price: Number(edit.price),
        stock: Number(edit.stock),
        description: '由活动推荐引擎自动建议的惜食盲盒',
        coverImage: item.value.coverImage || (item.value.items[0] && item.value.items[0].productImage) || null,
        items: item.value.items.map((i) => ({ productId: i.productId, quantity: i.quantity }))
      }
      await merchantBlindBoxCreate(payload)
      ElMessage.success('已生成惜食盲盒，前台盲盒页将同步展示')
      router.push('/merchant/blind-box')
      return
    }
    if (type.value === 'SOLARTERM') {
      const prods = (item.value.matchedProducts || []).filter((p) => selectedSeasonal.value.includes(p.productId))
      if (!prods.length) {
        ElMessage.warning('请至少选择 1 款当季商品')
        return
      }
      let ok = 0
      for (const p of prods) {
        const start = Date.now() + 60 * 60e3
        const end = start + 2 * 3600e3
        await createActivity({
          type: 'SECKILL',
          productId: p.productId,
          title: `${item.value.termName}·${p.productName}`,
          price: Number((p.price * 0.8).toFixed(2)),
          stock: 20,
          limitPerUser: 2,
          startTime: fmtTime(start),
          endTime: fmtTime(end),
          source: 'solar-term'
        })
        ok += 1
      }
      ElMessage.success(`已为 ${ok} 款当季商品创建节气秒杀`)
      router.push('/merchant/activity-mine')
      return
    }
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

// 接口异常已由全局请求拦截器提示；此处兜底 catch，避免 load() 的 reject 冒泡到
// App.vue 的 onErrorCaptured 把整页替换成「页面出现异常」兜底页（与结算页同口径）
onMounted(() => load().catch(() => {}))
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
.detail-card.is-blindbox {
  border-left-color: var(--brand-green);
}
.detail-card.is-solarterm {
  border-left-color: var(--brand-accent-deep);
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
.is-blindbox .type-ribbon {
  background: var(--brand-green);
}
.is-solarterm .type-ribbon {
  background: var(--brand-accent-deep);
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
.season-thumb {
  background: var(--brand-green-tint);
}
.season-badge {
  font-size: 30px;
  font-weight: 800;
  color: var(--brand-green-deep);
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
.season-tip-text {
  font-size: var(--fs-sm);
  color: var(--brand-accent-text);
  margin-top: 6px;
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
/* 盲盒内含商品 */
.box-items-grid {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.box-item-row {
  display: flex;
  align-items: center;
  gap: 10px;
  background: var(--bg-hover);
  border-radius: var(--radius-sm);
  padding: 8px 12px;
}
.box-item-thumb {
  width: 40px;
  height: 40px;
  border-radius: var(--radius-sm);
  object-fit: cover;
  flex: none;
}
.box-item-name {
  flex: 1;
  min-width: 0;
  font-weight: 600;
  color: var(--text-1);
}
.box-item-qty {
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.box-item-price {
  color: var(--brand-price);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
/* 节气勾选 */
.season-check {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.season-check-row {
  width: 100%;
}
.season-check-row :deep(.el-checkbox) {
  width: 100%;
  margin-right: 0;
  display: flex;
  align-items: center;
}
.season-check-thumb {
  width: 36px;
  height: 36px;
  border-radius: var(--radius-sm);
  object-fit: cover;
  margin-right: 10px;
}
.season-check-name {
  flex: 1;
  font-weight: 600;
  color: var(--text-1);
}
.season-check-price {
  color: var(--brand-price);
  font-weight: 700;
}
@media (max-width: 768px) {
  .detail-top {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
