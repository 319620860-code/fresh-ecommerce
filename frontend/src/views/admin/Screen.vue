<template>
  <div class="screen-root">
    <!-- 设计稿固定 1920×1080，按视口等比缩放：大屏/投影/笔记本都能完整铺满且不变形 -->
    <div class="screen-canvas" :style="{ transform: `scale(${scale})` }">
      <header class="hd">
        <div class="hd-left">
          <span class="dot"></span>
          <span class="brand">鲜达生鲜</span>
          <span class="brand-sub">FRESH DELIVERY · 运营指挥中心</span>
        </div>
        <div class="hd-mid">实时经营数据大屏</div>
        <div class="hd-right">
          <span class="clock">{{ clock }}</span>
          <span class="refresh" :class="{ err: loadFailed }">
            {{ loadFailed ? '数据异常' : `${countdown}s 后刷新` }}
          </span>
          <span class="exit" @click="onExit">退出</span>
        </div>
      </header>

      <main class="bd">
        <!-- 左列 -->
        <section class="col col-left">
          <div class="panel">
            <div class="panel-title">今日经营</div>
            <div class="kpi-grid">
              <div class="kpi" v-for="k in todayKpis" :key="k.label">
                <div class="kpi-label">{{ k.label }}</div>
                <div class="kpi-value" :class="k.tone">{{ k.value }}</div>
                <div class="kpi-sub">{{ k.sub }}</div>
              </div>
            </div>
          </div>

          <div class="panel grow">
            <div class="panel-title">品类销售占比</div>
            <div ref="pieRef" class="chart"></div>
          </div>
        </section>

        <!-- 中列 -->
        <section class="col col-mid">
          <div class="hero-block">
            <div class="hero-label">今日净销售额（元）</div>
            <div class="hero-value tabular-nums">{{ fmtMoney(ov.todayNetSales != null ? ov.todayNetSales : ov.todaySales) }}</div>
            <div class="hero-sub">
              毛额 {{ fmtMoney(ov.todaySales) }} · 客单价 {{ fmtMoney(ov.todayAvgOrderValue) }} · 已支付 {{ num(ov.todayPaidOrders) }} 单
            </div>
          </div>

          <div class="panel grow">
            <div class="panel-title">近 7 日销售与订单趋势</div>
            <div ref="trendRef" class="chart"></div>
          </div>

          <div class="panel funnel-panel">
            <div class="panel-title">用户转化漏斗</div>
            <div class="funnel">
              <div class="funnel-step" v-for="(s, i) in funnel" :key="s.label">
                <div class="funnel-bar" :style="{ width: s.width, opacity: 1 - i * 0.22 }">
                  <span>{{ s.label }}</span>
                  <b>{{ num(s.value) }}</b>
                </div>
                <div class="funnel-rate" v-if="s.rate != null">{{ s.rate }}</div>
              </div>
            </div>
          </div>
        </section>

        <!-- 右列 -->
        <section class="col col-right">
          <div class="panel grow">
            <div class="panel-title">店铺销售 TOP5</div>
            <div class="rank-list">
              <div class="rank-item" v-for="(m, i) in merchantTop" :key="m.merchantId">
                <span class="rank-no" :class="'no' + (i + 1)">{{ i + 1 }}</span>
                <span class="rank-name ellipsis">{{ m.shopName }}</span>
                <span class="rank-bar"><i :style="{ width: m.width }"></i></span>
                <span class="rank-value tabular-nums">{{ fmtMoney(m.salesAmount) }}</span>
              </div>
              <div v-if="!merchantTop.length" class="panel-empty">暂无销售数据</div>
            </div>
          </div>

          <div class="panel">
            <div class="panel-title">风险与履约</div>
            <div class="risk-grid">
              <div class="risk">
                <div class="risk-label">损耗率</div>
                <div class="risk-value" :class="{ bad: Number(ov.lossRate) >= 5 }">{{ fmtRate(ov.lossRate) }}</div>
              </div>
              <div class="risk">
                <div class="risk-label">临期货值（元）</div>
                <div class="risk-value">{{ fmtMoney(ov.nearExpiryValue) }}</div>
              </div>
              <div class="risk">
                <div class="risk-label">待发货订单</div>
                <div class="risk-value">{{ num(ov.pendingShipment) }}</div>
              </div>
              <div class="risk">
                <div class="risk-label">滞销 SKU</div>
                <div class="risk-value">{{ num(ov.slowMovingSkuCount) }}</div>
              </div>
            </div>
          </div>

          <div class="panel">
            <div class="panel-title">平台规模</div>
            <div class="scale-list">
              <div class="scale-row"><span>累计用户</span><b>{{ num(ov.totalUsers) }}</b></div>
              <div class="scale-row"><span>入驻商家</span><b>{{ num(ov.approvedMerchants) }} / {{ num(ov.totalMerchants) }}</b></div>
              <div class="scale-row"><span>在架商品</span><b>{{ num(ov.totalProducts) }}</b></div>
              <div class="scale-row"><span>累计订单</span><b>{{ num(ov.totalOrders) }}</b></div>
              <div class="scale-row"><span>累计销售额</span><b>{{ fmtMoney(ov.totalSales) }}</b></div>
            </div>
          </div>
        </section>
      </main>

      <footer class="ft">
        <span>数据口径：销售额按支付时间归属；净额 = 毛额 − 退款 − 平台赔付</span>
        <span class="ft-right">更新于 {{ updatedAt || '—' }}</span>
      </footer>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useRouter } from 'vue-router'
import { adminOverview, adminAnalytics } from '@/api/admin'
import { echarts } from '@/utils/echartsTheme'

const router = useRouter()

const DESIGN_W = 1920
const DESIGN_H = 1080
const REFRESH_SECONDS = 30

const scale = ref(1)
const clock = ref('')
const countdown = ref(REFRESH_SECONDS)
const updatedAt = ref('')
const loadFailed = ref(false)

const ov = ref({})
const pieRef = ref(null)
const trendRef = ref(null)

let pieChart = null
let trendChart = null
let timer = null
let clockTimer = null
const analytics = ref({})

/* ---------------- 格式化 ---------------- */
const num = (v) => {
  const n = Number(v)
  if (!isFinite(n)) return '0'
  return n.toLocaleString('zh-CN')
}
const fmtMoney = (v) => {
  const n = Number(v)
  if (!isFinite(n)) return '0.00'
  // 大额压缩显示：千万级用「亿」，十万级用「万」，避免大屏数字被截断
  if (Math.abs(n) >= 1e8) return (n / 1e8).toFixed(2) + ' 亿'
  if (Math.abs(n) >= 1e5) return (n / 1e4).toFixed(1) + ' 万'
  return n.toFixed(2)
}
const fmtRate = (v) => {
  const n = Number(v)
  if (!isFinite(n)) return '0.00%'
  return n.toFixed(2) + '%'
}

/* ---------------- 派生数据 ---------------- */
const todayKpis = computed(() => {
  const o = ov.value || {}
  return [
    { label: '今日订单', value: num(o.todayOrders), sub: `已支付 ${num(o.todayPaidOrders)} 单`, tone: '' },
    { label: '今日销售额（元）', value: fmtMoney(o.todaySales), sub: '毛额口径', tone: 'good' },
    { label: '客单价（元）', value: fmtMoney(o.todayAvgOrderValue), sub: '按已支付订单', tone: '' },
    { label: '采购金额（元）', value: fmtMoney(o.purchaseAmount), sub: `损耗 ${fmtMoney(o.lossAmount)}`, tone: '' }
  ]
})

const merchantTop = computed(() => {
  const list = (analytics.value && analytics.value.merchantRank) || []
  const top = list.slice(0, 5)
  const max = Math.max(1, ...top.map((m) => Number(m.salesAmount) || 0))
  return top.map((m) => ({
    merchantId: m.merchantId,
    shopName: m.shopName || `商家 ${m.merchantId}`,
    salesAmount: m.salesAmount,
    width: Math.max(6, Math.round(((Number(m.salesAmount) || 0) / max) * 100)) + '%'
  }))
})

const funnel = computed(() => {
  const f = (analytics.value && analytics.value.conversionFunnel) || {}
  const view = Number(f.viewUsers) || 0
  const cart = Number(f.cartUsers) || 0
  const order = Number(f.orderUsers) || 0
  const max = Math.max(1, view)
  const pct = (a, b) => (b > 0 ? ((a / b) * 100).toFixed(1) + '%' : '—')
  return [
    { label: '浏览用户', value: view, width: '100%', rate: null },
    { label: '加购用户', value: cart, width: Math.max(12, (cart / max) * 100) + '%', rate: `浏览→加购 ${pct(cart, view)}` },
    { label: '下单用户', value: order, width: Math.max(10, (order / max) * 100) + '%', rate: `加购→下单 ${pct(order, cart)}` }
  ]
})

/* ---------------- 图表 ---------------- */
const DARK = {
  text: '#c8d8cf',
  textDim: '#7f938a',
  split: 'rgba(148,196,168,0.14)',
  axis: 'rgba(148,196,168,0.28)'
}

function renderPie() {
  if (!pieRef.value) return
  pieChart = pieChart || echarts.init(pieRef.value)
  const list = (analytics.value && analytics.value.categorySales) || []
  const data = list.slice(0, 6).map((c) => ({ name: c.categoryName, value: Number(c.salesAmount) || 0 }))
  pieChart.setOption(
    {
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'item',
        backgroundColor: 'rgba(12,32,24,0.94)',
        borderColor: 'rgba(148,196,168,0.3)',
        textStyle: { color: '#e6f2eb', fontSize: 13 },
        valueFormatter: (v) => '¥ ' + Number(v).toLocaleString('zh-CN')
      },
      legend: {
        orient: 'vertical',
        right: 4,
        top: 'center',
        itemWidth: 10,
        itemHeight: 10,
        itemGap: 14,
        textStyle: { color: DARK.text, fontSize: 14 }
      },
      series: [
        {
          type: 'pie',
          radius: ['46%', '72%'],
          center: ['36%', '52%'],
          avoidLabelOverlap: true,
          itemStyle: { borderColor: 'rgba(9,24,18,0.9)', borderWidth: 2, borderRadius: 4 },
          label: { show: false },
          emphasis: { label: { show: true, color: '#fff', fontSize: 15, fontWeight: 600, formatter: '{b}\n{d}%' } },
          data
        }
      ]
    },
    true
  )
}

function renderTrend() {
  if (!trendRef.value) return
  trendChart = trendChart || echarts.init(trendRef.value)
  const list = (analytics.value && analytics.value.dailyTrend) || []
  const days = list.map((d) => String(d.statDate || '').slice(5))
  const sales = list.map((d) => Number(d.salesAmount) || 0)
  const orders = list.map((d) => Number(d.orderCount) || 0)
  trendChart.setOption(
    {
      backgroundColor: 'transparent',
      grid: { left: 56, right: 56, top: 34, bottom: 30 },
      tooltip: {
        trigger: 'axis',
        backgroundColor: 'rgba(12,32,24,0.94)',
        borderColor: 'rgba(148,196,168,0.3)',
        textStyle: { color: '#e6f2eb', fontSize: 13 }
      },
      legend: { right: 8, top: 0, itemWidth: 12, itemHeight: 8, textStyle: { color: DARK.text, fontSize: 13 } },
      xAxis: {
        type: 'category',
        data: days,
        axisLine: { lineStyle: { color: DARK.axis } },
        axisTick: { show: false },
        axisLabel: { color: DARK.textDim, fontSize: 13 }
      },
      yAxis: [
        {
          type: 'value',
          name: '销售额',
          nameTextStyle: { color: DARK.textDim, fontSize: 12 },
          axisLabel: { color: DARK.textDim, fontSize: 12 },
          splitLine: { lineStyle: { color: DARK.split } }
        },
        {
          type: 'value',
          name: '订单数',
          nameTextStyle: { color: DARK.textDim, fontSize: 12 },
          axisLabel: { color: DARK.textDim, fontSize: 12 },
          splitLine: { show: false }
        }
      ],
      series: [
        {
          name: '销售额',
          type: 'line',
          smooth: true,
          showSymbol: true,
          symbolSize: 7,
          data: sales,
          lineStyle: { width: 3, color: '#34d399' },
          itemStyle: { color: '#34d399' },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(52,211,153,0.42)' },
              { offset: 1, color: 'rgba(52,211,153,0.02)' }
            ])
          }
        },
        {
          name: '订单数',
          type: 'bar',
          yAxisIndex: 1,
          barWidth: 14,
          data: orders,
          itemStyle: {
            borderRadius: [4, 4, 0, 0],
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(96,165,250,0.9)' },
              { offset: 1, color: 'rgba(96,165,250,0.25)' }
            ])
          }
        }
      ]
    },
    true
  )
}

/* ---------------- 数据加载 ---------------- */
async function loadAll() {
  try {
    const [overviewRes, statsRes] = await Promise.all([adminOverview(), adminAnalytics()])
    // 注意：请求拦截器解包的是「HTTP 响应」，返回的仍是 Result 信封 { code, message, data }，
    // 真正的业务数据在 .data 里。这里少写一层 .data 会静默拿到信封对象，
    // 所有字段读出来都是 undefined，页面表现为「全是 0」却不报错（视觉验证时踩到过）。
    ov.value = (overviewRes && overviewRes.data) || {}
    analytics.value = (statsRes && statsRes.data) || {}
    loadFailed.value = false
    const d = new Date()
    const p = (x) => (x < 10 ? '0' + x : '' + x)
    updatedAt.value = `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
    await nextTick()
    renderPie()
    renderTrend()
  } catch (e) {
    // 大屏不弹 toast（投影时弹窗很突兀），改为右上角状态变色 + 保留上一次数据
    loadFailed.value = true
  } finally {
    countdown.value = REFRESH_SECONDS
  }
}

function onResize() {
  scale.value = Math.min(window.innerWidth / DESIGN_W, window.innerHeight / DESIGN_H)
  pieChart && pieChart.resize()
  trendChart && trendChart.resize()
}

function tickClock() {
  const d = new Date()
  const p = (x) => (x < 10 ? '0' + x : '' + x)
  clock.value = `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
  if (countdown.value > 0) countdown.value -= 1
}

function onExit() {
  router.push('/admin/dashboard')
}

onMounted(async () => {
  onResize()
  window.addEventListener('resize', onResize)
  tickClock()
  clockTimer = setInterval(tickClock, 1000)
  await loadAll()
  timer = setInterval(loadAll, REFRESH_SECONDS * 1000)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  clearInterval(clockTimer)
  clearInterval(timer)
  pieChart && pieChart.dispose()
  trendChart && trendChart.dispose()
  pieChart = null
  trendChart = null
})
</script>

<style scoped>
.screen-root {
  position: fixed;
  inset: 0;
  background: radial-gradient(1200px 700px at 50% -10%, #0f3b28 0%, #07130e 55%, #040a07 100%);
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}

.screen-canvas {
  width: 1920px;
  height: 1080px;
  transform-origin: center center;
  color: #d9e8df;
  display: flex;
  flex-direction: column;
  padding: 24px 36px 20px;
  box-sizing: border-box;
}

/* ---------- 头部 ---------- */
.hd {
  height: 84px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid rgba(148, 196, 168, 0.18);
  position: relative;
}
.hd-left { display: flex; align-items: center; gap: 14px; }
.dot {
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #34d399;
  box-shadow: 0 0 14px #34d399;
}
.brand { font-size: 30px; font-weight: 800; letter-spacing: 2px; color: #ecfdf5; }
.brand-sub { font-size: 13px; color: #6f8b7d; letter-spacing: 3px; }
.hd-mid {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 8px;
  color: #eafaf1;
  text-shadow: 0 0 24px rgba(52, 211, 153, 0.45);
}
.hd-right { display: flex; align-items: center; gap: 20px; font-size: 15px; color: #8fae9f; }
.clock { font-variant-numeric: tabular-nums; }
.refresh { color: #4ade80; }
.refresh.err { color: #f87171; }
.exit {
  cursor: pointer;
  padding: 6px 16px;
  border: 1px solid rgba(148, 196, 168, 0.35);
  border-radius: 999px;
  color: #b9d2c6;
}
.exit:hover { background: rgba(148, 196, 168, 0.12); }

/* ---------- 主体三列 ---------- */
.bd {
  flex: 1;
  display: grid;
  grid-template-columns: 470px 1fr 470px;
  gap: 22px;
  padding: 20px 0;
  min-height: 0;
}
.col { display: flex; flex-direction: column; gap: 18px; min-height: 0; }
.grow { flex: 1; min-height: 0; }

.panel {
  background: linear-gradient(180deg, rgba(20, 52, 39, 0.72) 0%, rgba(11, 30, 22, 0.72) 100%);
  border: 1px solid rgba(148, 196, 168, 0.16);
  border-radius: 12px;
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04);
}
.panel-title {
  font-size: 16px;
  font-weight: 700;
  color: #d6f2e4;
  letter-spacing: 1px;
  padding-left: 12px;
  position: relative;
  margin-bottom: 12px;
  flex-shrink: 0;
}
.panel-title::before {
  content: '';
  position: absolute;
  left: 0;
  top: 3px;
  bottom: 3px;
  width: 3px;
  border-radius: 2px;
  background: linear-gradient(180deg, #34d399, rgba(52, 211, 153, 0.1));
}
.chart { flex: 1; min-height: 0; width: 100%; }
.panel-empty { color: #5f776c; font-size: 14px; padding: 20px 0; text-align: center; }

/* ---------- 今日 KPI ---------- */
.kpi-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.kpi {
  background: rgba(52, 211, 153, 0.06);
  border: 1px solid rgba(52, 211, 153, 0.14);
  border-radius: 10px;
  padding: 12px 14px;
}
.kpi-label { font-size: 13px; color: #7f938a; }
.kpi-value { font-size: 30px; font-weight: 800; color: #ecfdf5; font-variant-numeric: tabular-nums; line-height: 1.3; }
.kpi-value.good { color: #4ade80; }
.kpi-sub { font-size: 12px; color: #647a6e; }

/* ---------- 中央大数字 ---------- */
.hero-block {
  text-align: center;
  padding: 16px 0 6px;
  flex-shrink: 0;
}
.hero-label { font-size: 15px; color: #7f938a; letter-spacing: 2px; }
.hero-value {
  font-size: 76px;
  font-weight: 900;
  line-height: 1.1;
  letter-spacing: -2px;
  background: linear-gradient(180deg, #ffffff 20%, #4ade80 120%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  filter: drop-shadow(0 0 24px rgba(52, 211, 153, 0.28));
}
.hero-sub { font-size: 14px; color: #8fae9f; margin-top: 4px; }

/* ---------- 漏斗 ---------- */
.funnel-panel { flex-shrink: 0; }
.funnel { display: flex; flex-direction: column; gap: 8px; }
.funnel-step { display: flex; align-items: center; gap: 14px; }
.funnel-bar {
  height: 38px;
  border-radius: 8px;
  background: linear-gradient(90deg, #34d399 0%, rgba(52, 211, 153, 0.25) 100%);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 16px;
  min-width: 140px;
  transition: width 0.6s ease;
}
.funnel-bar span { font-size: 14px; color: #042a1c; font-weight: 700; }
.funnel-bar b { font-size: 20px; color: #042a1c; font-variant-numeric: tabular-nums; }
.funnel-rate { font-size: 13px; color: #7f938a; white-space: nowrap; }

/* ---------- 店铺排行 ---------- */
.rank-list { display: flex; flex-direction: column; gap: 14px; }
.rank-item { display: flex; align-items: center; gap: 12px; }
.rank-no {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  background: rgba(148, 196, 168, 0.16);
  color: #b9d2c6;
  font-size: 13px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.rank-no.no1 { background: #f59e0b; color: #241703; }
.rank-no.no2 { background: #cbd5e1; color: #1c2530; }
.rank-no.no3 { background: #d97706; color: #2a1602; }
.rank-name { width: 130px; font-size: 14px; color: #d9e8df; flex-shrink: 0; }
.rank-bar { flex: 1; height: 8px; border-radius: 999px; background: rgba(148, 196, 168, 0.14); overflow: hidden; }
.rank-bar i { display: block; height: 100%; border-radius: 999px; background: linear-gradient(90deg, #34d399, #22d3ee); }
.rank-value { width: 92px; text-align: right; font-size: 14px; color: #4ade80; font-weight: 700; }
.ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* ---------- 风险 ---------- */
.risk-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.risk {
  background: rgba(96, 165, 250, 0.06);
  border: 1px solid rgba(96, 165, 250, 0.14);
  border-radius: 10px;
  padding: 12px 14px;
}
.risk-label { font-size: 13px; color: #7f938a; }
.risk-value { font-size: 28px; font-weight: 800; color: #dbeafe; font-variant-numeric: tabular-nums; }
.risk-value.bad { color: #fb923c; }

/* ---------- 规模 ---------- */
.scale-list { display: flex; flex-direction: column; gap: 10px; }
.scale-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  color: #8fae9f;
  padding-bottom: 8px;
  border-bottom: 1px dashed rgba(148, 196, 168, 0.14);
}
.scale-row:last-child { border-bottom: none; padding-bottom: 0; }
.scale-row b { color: #ecfdf5; font-size: 19px; font-variant-numeric: tabular-nums; }

/* ---------- 底部 ---------- */
.ft {
  height: 40px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: #5f776c;
  border-top: 1px solid rgba(148, 196, 168, 0.14);
}
</style>
