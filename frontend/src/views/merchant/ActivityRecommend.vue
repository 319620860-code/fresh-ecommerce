<template>
  <div class="activity-recommend">
    <div class="toolbar">
      <el-button type="primary" :loading="loading" style="margin-left:auto" @click="load">
        <el-icon><Refresh /></el-icon> 重新计算推荐
      </el-button>
    </div>

    <!-- 引擎参数 KPI -->
    <el-row :gutter="16" class="engine-row" v-if="rec.config">
      <el-col :xs="12" :sm="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">秒杀窗口</div>
          <div class="kpi-value">{{ rec.config.seckillWindowHours }}<span class="unit">小时</span></div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">库存安全系数</div>
          <div class="kpi-value">×{{ rec.config.stockSafetyFactor }}</div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">折扣下限</div>
          <div class="kpi-value">{{ rateText(rec.config.minRate) }}<span class="unit">折</span></div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">采用预测模型</div>
          <div class="kpi-value model">{{ rec.config.forecastModel || '历史基准' }}</div>
        </el-card>
      </el-col>
    </el-row>
    <div class="engine-hint" v-if="rec.config">
      数据基准日 {{ rec.config.dataAsOf }} · 预售窗口 {{ rec.config.presaleWindowDays }} 天 · 发货前置 {{ rec.config.presaleDeliveryLeadDays }} 天
    </div>

    <!-- 计算链路说明（裸 collapse 承载标题：默认收起，展开后含输入/规则/输出三节） -->
    <el-collapse class="chain-collapse">
      <el-collapse-item name="chain">
        <template #title>
          <span class="chain-title"><el-icon><Cpu /></el-icon> 自动计算链路说明（点击展开）</span>
        </template>
          <div class="chain-section">
            <div class="chain-sec-title">① 数据输入（系统已沉淀，无需商家手填）</div>
            <div class="chain-grid">
              <div><b>商品主数据</b>：库存、临期日、保质期、新鲜度、产地、售价等；</div>
              <div><b>历史销量 sales_daily</b>：近 14 天逐品日均 avgDaily，及全店均值 avgAll（判定动销偏慢）；</div>
              <div><b>销量预测 SalesForecastService</b>（复用）：门店级未来日销，活动窗口预测需求 = avgDaily × 窗口时长；</div>
              <div><b>定价规则 PricingRules</b>（复用）：临期紧迫度 + 库存周转 + 动销热度 → 建议折扣率。</div>
            </div>
          </div>
          <div class="chain-section">
            <div class="chain-sec-title">② 计算规则</div>
            <div class="chain-grid">
              <div><b>库存阈值触发</b>：可售 &lt; 7 天且不临期 → 跳过；产地直发且新鲜 → 预售；临期 / 积压 / 动销慢 → 秒杀。</div>
              <div><b>销量预测定库存</b>：秒杀库存 = min(库存, max(10, 预测需求×安全系数))；预售库存 = 预测需求×1.5（锁量）。</div>
              <div><b>智能定价</b>：秒杀价 = 原价×规则折扣（下限 5 折）；预售价 = 原价×max(0.90, 折扣)。</div>
              <div><b>智能排期</b>：秒杀择早市 10:00 / 晚市 18:00 / 次日 10:00 首个未来档位，窗口 2h；预售开订→截单+3天→发货+前置。</div>
            </div>
          </div>
          <div class="chain-section">
            <div class="chain-sec-title">③ 推荐结果怎么读</div>
            <div class="chain-grid">
              <div><b>秒杀建议</b>：每条含建议标题、秒杀价、库存、限购与起止时间，并附推荐理由与预估效果；</div>
              <div><b>预售建议</b>：含开订时间、截单与发货安排（按预测需求锁定库存）；</div>
              <div><b>未入选商品</b>：附原因说明（如"库存紧俏，维持原价"），可直接采纳建议一键创建活动。</div>
            </div>
          </div>
        </el-collapse-item>
      </el-collapse>

    <!-- 智能推荐（紧凑列表，详情见单独页面） -->
    <el-card class="rec-card" shadow="never" v-loading="loading">
      <template #header>
        <div class="card-head">
          <span class="chain-title"><el-icon><MagicStick /></el-icon> 智能推荐（系统自动生成）</span>
          <el-radio-group v-model="recTab" size="small">
            <el-radio-button value="seckill">秒杀 {{ rec.seckill.length }}</el-radio-button>
            <el-radio-button value="presale">预售 {{ rec.presale.length }}</el-radio-button>
            <el-radio-button value="blindbox">惜食盲盒 {{ rec.blindBox.length }}</el-radio-button>
            <el-radio-button value="solarterm">节气推荐 {{ rec.solarTerm.length }}</el-radio-button>
          </el-radio-group>
        </div>
      </template>

      <el-tabs v-model="recTab" class="rec-tabs">
        <el-tab-pane label="秒杀推荐" name="seckill">
          <div v-if="!rec.seckill.length" class="empty-tip">暂无秒杀推荐（当前商品多为紧俏或动销正常）</div>
          <div class="rec-list">
            <div v-for="item in pagedSeckill" :key="'s' + item.productId" class="rec-row is-seckill">
              <span class="type-ribbon">秒杀</span>
              <div class="row-thumb">
                <LazyImg v-if="isImageRef(item.productImage)" :src="item.productImage" class="thumb-img" />
                <span v-else class="prod-emoji"><el-icon><Box /></el-icon></span>
              </div>
              <div class="row-main">
                <div class="row-name">
                  <span class="nm">{{ item.productName }}</span>
                  <el-tag size="small" :type="urgencyType(item.urgency)">{{ urgencyText(item.urgency) }}</el-tag>
                  <span class="row-score">推荐强度 {{ item.score }}</span>
                </div>
                <div class="row-chips">
                  <span class="chip">库存 <b>{{ item.inputs?.stock }}</b></span>
                  <span class="chip">日均销 <b>{{ item.inputs?.avgDaily }}</b></span>
                  <span class="chip">可售 <b>{{ item.inputs?.daysToStockout }}</b> 天</span>
                  <span class="chip">临期 <b>{{ item.inputs?.daysToExpiry }}</b> 天</span>
                  <span class="chip">预测需求 <b>{{ item.inputs?.forecastDemand }}</b></span>
                </div>
                <div class="row-reasons">
                  <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
                </div>
              </div>
              <div class="row-price">
                <span class="price-now">¥{{ fmt2(item.suggestSeckillPrice) }}</span>
                <span class="price-was">¥{{ fmt2(item.inputs?.price) }}</span>
                <el-tag size="small" type="danger" effect="dark">{{ rateText(item.suggestRate) }} 折</el-tag>
              </div>
              <el-button type="primary" size="small" @click="goDetail(item, 'SECKILL')">
                查看详情<el-icon><ArrowRight /></el-icon>
              </el-button>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="预售推荐" name="presale">
          <div v-if="!rec.presale.length" class="empty-tip">暂无预售推荐（需产地直发且有动销的商品）</div>
          <div class="rec-list">
            <div v-for="item in pagedPresale" :key="'p' + item.productId" class="rec-row is-presale">
              <span class="type-ribbon">预售</span>
              <div class="row-thumb">
                <LazyImg v-if="isImageRef(item.productImage)" :src="item.productImage" class="thumb-img" />
                <span v-else class="prod-emoji"><el-icon><Box /></el-icon></span>
              </div>
              <div class="row-main">
                <div class="row-name">
                  <span class="nm">{{ item.productName }}</span>
                  <el-tag size="small" :type="urgencyType(item.urgency)">{{ urgencyText(item.urgency) }}</el-tag>
                  <span class="row-score">推荐强度 {{ item.score }}</span>
                </div>
                <div class="row-chips">
                  <span class="chip">库存 <b>{{ item.inputs?.stock }}</b></span>
                  <span class="chip">日均销 <b>{{ item.inputs?.avgDaily }}</b></span>
                  <span class="chip">可售 <b>{{ item.inputs?.daysToStockout }}</b> 天</span>
                  <span class="chip">临期 <b>{{ item.inputs?.daysToExpiry }}</b> 天</span>
                  <span class="chip">预测需求 <b>{{ item.inputs?.forecastDemand }}</b></span>
                </div>
                <div class="row-reasons">
                  <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
                </div>
              </div>
              <div class="row-price">
                <span class="price-now">¥{{ fmt2(item.suggestPresalePrice) }}</span>
                <span class="price-was">¥{{ fmt2(item.inputs?.price) }}</span>
                <el-tag size="small" type="warning" effect="dark">{{ rateText(item.suggestRate) }} 折</el-tag>
              </div>
              <el-button type="primary" size="small" @click="goDetail(item, 'PRESALE')">
                查看详情<el-icon><ArrowRight /></el-icon>
              </el-button>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="惜食盲盒推荐" name="blindbox">
          <div v-if="!rec.blindBox.length" class="empty-tip">暂无盲盒推荐（需有 2 件及以上临期 / 积压商品可成组）</div>
          <div class="rec-list">
            <div v-for="item in pagedBlindBox" :key="item.key" class="rec-row is-blindbox">
              <span class="type-ribbon">盲盒</span>
              <div class="row-thumb">
                <LazyImg v-if="isImageRef(item.coverImage)" :src="item.coverImage" class="thumb-img" />
                <span v-else class="prod-emoji"><el-icon><Box /></el-icon></span>
              </div>
              <div class="row-main">
                <div class="row-name">
                  <span class="nm">{{ item.suggestTitle }}</span>
                  <el-tag size="small" :type="urgencyType(item.urgency)">{{ urgencyText(item.urgency) }}</el-tag>
                  <span class="row-score">推荐强度 {{ item.score }}</span>
                </div>
                <div class="row-chips">
                  <span class="chip">内含 <b>{{ item.itemCount }}</b> 件</span>
                  <span class="chip">原价合计 <b>¥{{ fmt2(item.originalTotal) }}</b></span>
                  <span class="chip">建议份数 <b>{{ item.suggestStock }}</b></span>
                </div>
                <div class="box-items">
                  <span v-for="it in item.items" :key="it.productId" class="box-item">
                    <LazyImg v-if="isImageRef(it.productImage)" :src="it.productImage" class="box-item-img" />
                    <span v-else class="box-item-emoji"><el-icon><Box /></el-icon></span>
                    <span class="box-item-name">{{ it.productName }}</span>
                  </span>
                </div>
                <div class="row-reasons">
                  <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
                </div>
              </div>
              <div class="row-price">
                <span class="price-now">¥{{ fmt2(item.suggestPrice) }}</span>
                <span class="price-was">¥{{ fmt2(item.originalTotal) }}</span>
                <el-tag size="small" type="success" effect="dark">省 {{ item.savePercent }}%</el-tag>
              </div>
              <el-button type="primary" size="small" @click="goDetail(item, 'BLINDBOX')">
                查看详情<el-icon><ArrowRight /></el-icon>
              </el-button>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="节气推荐" name="solarterm">
          <div v-if="!rec.solarTerm.length" class="empty-tip">暂无节气推荐</div>
          <div class="rec-list">
            <div v-for="item in pagedSolarTerm" :key="item.termName" class="rec-row is-solarterm">
              <span class="type-ribbon">节气</span>
              <div class="row-thumb season-thumb">
                <span class="season-badge">{{ item.seasonLabel }}</span>
              </div>
              <div class="row-main">
                <div class="row-name">
                  <span class="nm">{{ item.suggestTitle }}</span>
                  <el-tag size="small" type="warning" effect="plain">{{ item.termName }}</el-tag>
                  <span class="row-score">推荐强度 {{ item.score }}</span>
                </div>
                <div class="row-chips">
                  <span class="chip">节气 <b>{{ item.termName }}→{{ item.nextName }}</b></span>
                  <span class="chip">当季时令品 <b>{{ item.matchedCount }}</b> 款</span>
                </div>
                <div class="box-items">
                  <span v-for="it in item.matchedProducts" :key="it.productId" class="box-item">
                    <LazyImg v-if="isImageRef(it.productImage)" :src="it.productImage" class="box-item-img" />
                    <span v-else class="box-item-emoji"><el-icon><Box /></el-icon></span>
                    <span class="box-item-name">{{ it.productName }}</span>
                  </span>
                  <span v-if="!item.matchedProducts.length" class="box-item box-item-empty">暂无精确匹配，建议上架当季新品</span>
                </div>
                <div class="row-reasons">
                  <el-tag v-for="(r, ri) in item.reasons" :key="ri" size="small" type="info" effect="plain" class="reason-tag">{{ r }}</el-tag>
                </div>
              </div>
              <div class="row-price solar-price">
                <span class="season-tip">{{ item.tip }}</span>
              </div>
              <el-button type="primary" size="small" @click="goDetail(item, 'SOLARTERM')">
                查看详情<el-icon><ArrowRight /></el-icon>
              </el-button>
            </div>
          </div>
        </el-tab-pane>
      </el-tabs>

      <el-pagination
        v-if="currentListLength > REC_PAGE_SIZE"
        v-model:current-page="recPage"
        :page-size="REC_PAGE_SIZE"
        :total="currentListLength"
        layout="total, prev, pager, next"
        class="rec-pager"
        @current-change="recPage = $event"
      />

      <!-- 未入选商品：默认折叠，避免推荐卡下方再拖一屏 -->
      <el-collapse v-if="rec.skipped.length" class="skip-collapse">
        <el-collapse-item name="skipped">
          <template #title>
            <span class="skip-title">未入选（维持原价）· {{ rec.skipped.length }} 个</span>
          </template>
          <el-tag v-for="s in rec.skipped" :key="s.productId" size="small" type="warning" effect="plain" class="skip-tag">
            {{ s.productName }}：{{ s.reason }}
          </el-tag>
        </el-collapse-item>
      </el-collapse>
    </el-card>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import LazyImg from '@/components/LazyImg.vue'
import { isImageRef } from '@/utils/productImage'
import { activityRecommendations } from '@/api/merchantActivity'

const router = useRouter()
const rec = reactive({ config: null, seckill: [], presale: [], skipped: [], blindBox: [], solarTerm: [] })
const loading = ref(false)
const recTab = ref('seckill')

// 推荐列表分页：每页 2 条，保证首屏放得下（KPI + 链路说明 + 2 张推荐卡 + 分页），无需整页下拉
const REC_PAGE_SIZE = 2
const recPage = ref(1)
const pagedSeckill = computed(() => {
  const start = (recPage.value - 1) * REC_PAGE_SIZE
  return rec.seckill.slice(start, start + REC_PAGE_SIZE)
})
const pagedPresale = computed(() => {
  const start = (recPage.value - 1) * REC_PAGE_SIZE
  return rec.presale.slice(start, start + REC_PAGE_SIZE)
})
const pagedBlindBox = computed(() => {
  const start = (recPage.value - 1) * REC_PAGE_SIZE
  return rec.blindBox.slice(start, start + REC_PAGE_SIZE)
})
const pagedSolarTerm = computed(() => {
  const start = (recPage.value - 1) * REC_PAGE_SIZE
  return rec.solarTerm.slice(start, start + REC_PAGE_SIZE)
})
const currentListLength = computed(() => {
  if (recTab.value === 'seckill') return rec.seckill.length
  if (recTab.value === 'presale') return rec.presale.length
  if (recTab.value === 'blindbox') return rec.blindBox.length
  return rec.solarTerm.length
})
watch(recTab, () => { recPage.value = 1 })

async function load() {
  loading.value = true
  try {
    const r = await activityRecommendations()
    rec.config = r.data.config
    rec.seckill = r.data.seckill || []
    rec.presale = r.data.presale || []
    rec.skipped = r.data.skipped || []
    rec.blindBox = r.data.blindBox || []
    rec.solarTerm = r.data.solarTerm || []
    recPage.value = 1
  } finally {
    loading.value = false
  }
}

/** 跳转该推荐的详情页（详情页按 id + type 重新取数，保证内容与所选卡片对应） */
function goDetail(item, type) {
  const id = type === 'BLINDBOX' ? item.key : type === 'SOLARTERM' ? item.termName : item.productId
  router.push({ path: '/merchant/activity-recommend/detail', query: { productId: id, type } })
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
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 16px;
}
.engine-row {
  margin-bottom: 8px;
}
.kpi {
  border-radius: var(--radius-md);
}
.kpi-label {
  color: var(--text-4);
  font-size: var(--fs-sm);
}
.kpi-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--brand-green);
  margin-top: 4px;
  font-variant-numeric: tabular-nums;
}
.kpi-value .unit {
  font-size: var(--fs-sm);
  font-weight: 500;
  margin-left: 3px;
  color: var(--text-4);
}
.kpi-value.model {
  font-size: 16px;
  color: var(--brand-accent-text);
}
.engine-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 0 2px 12px;
}
.chain-collapse,
.rec-card {
  margin-bottom: 16px;
  border-radius: var(--radius-md);
}
.rec-pager {
  margin-top: 10px;
  justify-content: flex-end;
}
.chain-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 700;
  color: var(--text-1);
}
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 12px;
}
.chain-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 8px 24px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 1.8;
}
.chain-grid b {
  color: var(--brand-green-deep);
}
.chain-section + .chain-section {
  margin-top: 10px;
}
.chain-sec-title {
  font-size: var(--fs-sm);
  font-weight: 700;
  color: var(--text-1);
  margin-bottom: 4px;
}

/* —— 紧凑推荐列表（替代原先全量平铺卡片，缩短首屏高度） —— */
.rec-tabs {
  margin-top: 4px;
}
.rec-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rec-row {
  position: relative;
  display: flex;
  align-items: center;
  gap: 14px;
  border: 1px solid var(--border-1);
  border-left: 4px solid var(--border-1);
  border-radius: var(--radius-sm);
  padding: 10px 12px;
  background: var(--bg-card);
  transition: box-shadow 0.2s, transform 0.2s;
}
.rec-row:hover {
  box-shadow: var(--shadow-md);
}
.rec-row.is-seckill {
  border-left-color: var(--brand-price);
}
.rec-row.is-presale {
  border-left-color: var(--brand-accent);
}
.rec-row.is-blindbox {
  border-left-color: var(--brand-green);
}
.rec-row.is-solarterm {
  border-left-color: var(--brand-accent-deep);
}
.is-blindbox .type-ribbon {
  background: var(--brand-green);
}
.is-solarterm .type-ribbon {
  background: var(--brand-accent-deep);
}
/* 盲盒 / 节气内含商品预览 */
.box-items {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 5px;
}
.box-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  background: var(--bg-hover);
  border-radius: var(--radius-full);
  padding: 2px 10px 2px 2px;
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.box-item-img {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  object-fit: cover;
}
.box-item-emoji {
  font-size: 16px;
  line-height: 1;
  padding-left: 4px;
}
.box-item-name {
  max-width: 110px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.box-item-empty {
  background: transparent;
  color: var(--text-4);
}
/* 节气缩略角标 */
.season-thumb {
  background: var(--brand-green-tint);
}
.season-badge {
  font-size: 22px;
  font-weight: 800;
  color: var(--brand-green-deep);
  line-height: 1;
}
.solar-price {
  justify-content: flex-end;
}
.season-tip {
  font-size: var(--fs-xs);
  color: var(--brand-accent-text);
  text-align: right;
  max-width: 150px;
  line-height: 1.5;
}
.type-ribbon {
  position: absolute;
  top: 0;
  right: 0;
  font-size: var(--fs-xs);
  font-weight: 700;
  color: #fff;
  padding: 2px 10px;
  border-radius: 0 var(--radius-sm) 0 var(--radius-sm);
}
.is-seckill .type-ribbon {
  background: var(--brand-price);
}
.is-presale .type-ribbon {
  background: var(--brand-accent);
}
.row-thumb {
  width: 52px;
  height: 52px;
  border-radius: var(--radius-sm);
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
  font-size: 26px;
  line-height: 1;
}
.row-main {
  flex: 1;
  min-width: 0;
}
.row-name {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 5px;
}
.row-name .nm {
  font-weight: 600;
  font-size: var(--fs-md);
  color: var(--text-1);
}
.row-score {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.row-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 5px;
}
.chip {
  font-size: var(--fs-xs);
  color: var(--text-3);
  background: var(--bg-hover);
  border-radius: var(--radius-full);
  padding: 1px 9px;
}
.chip b {
  color: var(--text-1);
}
.row-reasons {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.reason-tag {
  margin: 0;
}
.row-price {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 3px;
  flex: none;
  min-width: 108px;
}
.price-now {
  font-size: var(--fs-lg);
  font-weight: 800;
  color: var(--brand-price);
  font-variant-numeric: tabular-nums;
}
.price-was {
  font-size: var(--fs-xs);
  color: var(--text-4);
  text-decoration: line-through;
}
.rec-row > .el-button {
  flex: none;
}
.empty-tip {
  color: var(--text-4);
  font-size: var(--fs-sm);
  padding: 24px 0;
  text-align: center;
}
.skip-collapse {
  margin-top: 12px;
  border-top: 1px dashed var(--border-1);
  padding-top: 8px;
}
.skip-title {
  font-size: var(--fs-sm);
  color: var(--text-3);
  font-weight: 600;
}
.skipped-title {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-bottom: 8px;
}
.skip-tag {
  margin: 0 6px 6px 0;
}
@media (max-width: 768px) {
  .toolbar {
    flex-direction: column;
  }
  .rec-row {
    flex-wrap: wrap;
  }
  .row-price {
    align-items: flex-start;
  }
}
</style>
