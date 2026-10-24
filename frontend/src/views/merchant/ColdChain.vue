<template>
  <div class="page-container" v-loading="loading">
    <!-- IoT 实时温控：MQTT over WSS 订阅公共 Broker 温度主题 -->
    <el-card class="section custom-card">
      <template #header>
        <div class="cc-head">
          <div class="cc-title">
            <span>冷链 IoT 实时温控</span>
            <span class="cc-sub">MQTT 探针上报 · 温度直接驱动发货超温拦截</span>
          </div>
          <div class="cc-head-right">
            <el-tag :type="mqttTag.type" effect="light" round size="small">
              <i class="dot" :class="[mqttTag.dot, { 'dot-pulse': mqttState === 'connected' }]"></i>{{ mqttTag.text }}
            </el-tag>
            <span class="cc-broker num">test.mosquitto.org:8081 · fresh/iot/temperature/+</span>
          </div>
        </div>
      </template>
      <div v-if="!loading && !probes.length" class="cc-empty">
        <div class="cc-empty-icon"><el-icon><Refrigerator /></el-icon></div>
        <div class="cc-empty-title">暂无冷链商品探针</div>
        <ol class="cc-empty-steps">
          <li>在「商品管理」中将商品标记为<b>必须冷链</b>并选择温区</li>
          <li>运行 <code>scripts/iot_simulator.py</code> 模拟探针上报（或接入真实网关）</li>
          <li>回到本页即可看到实时温度曲线与超温告警</li>
        </ol>
      </div>
      <div v-else class="probe-grid">
        <div
          v-for="p in probes"
          :key="p.id"
          class="probe-card"
          :class="{ 'probe-warn': p.warn, 'probe-active': selectedId === p.id }"
          @click="selectProbe(p)"
        >
          <div class="probe-top">
            <span class="probe-name" :title="p.name">{{ p.name }}</span>
            <el-tag :type="zoneType(p.zone)" size="small" round>{{ zoneLabel(p.zone) }}</el-tag>
          </div>
          <div class="probe-temp num" :class="{ 'temp-warn': p.warn }">
            {{ p.temp != null ? p.temp.toFixed(1) : '--' }}<small>℃</small>
            <span v-if="p.warn" class="warn-flag">超温</span>
          </div>
          <svg class="spark" viewBox="0 0 120 32" preserveAspectRatio="none">
            <polyline
              :points="sparkPoints(p)"
              fill="none"
              :stroke="p.warn ? STATUS.danger : STATUS.success"
              stroke-width="1.6"
              stroke-linejoin="round"
            />
          </svg>
          <div class="probe-bottom">
            <span class="probe-time num">{{ p.lastTime || '暂无上报' }}</span>
            <el-button
              size="small"
              text
              type="danger"
              :loading="breaching.has(p.id)"
              :disabled="breaching.has(p.id)"
              @click.stop="injectBreach(p)"
              >注入超温</el-button
            >
          </div>
        </div>
      </div>
    </el-card>

    <!-- 温度曲线：选中商品近 40 个采样点 + 温区上下限 -->
    <el-card class="section custom-card">
      <template #header>
        <div class="cc-chart-head">
          <span>温度曲线</span>
          <span class="cc-chart-sub">
            {{ selectedName || '（点击上方探针卡片选择商品）'
            }}<template v-if="selectedZoneLabel"> · {{ selectedZoneLabel }}</template>
          </span>
        </div>
      </template>
      <div ref="chartRef" class="chart"></div>
      <div class="cc-chart-foot">虚线为温区合规上下限，越线即超温（将被发货拦截）；数据来源含 MQTT 实时上报与后端周期采样。</div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { initBrandChart } from '@/utils/echartsTheme'
import mqtt from 'mqtt'
import { ElMessage } from 'element-plus'
import { merchantProducts } from '@/api/merchant'
import { coldChainTemperature, coldChainSimulateBreach } from '@/api/coldChain'
import { STATUS, ALPHA } from '@/utils/brandPalette'

// 公共 MQTT Broker（免注册）：浏览器走 WSS(8081)，后端走 TCP(1883) 订阅同一主题
const MQTT_URL = 'wss://test.mosquitto.org:8081'
const TOPIC = 'fresh/iot/temperature/+'
const MAX_POINTS = 40
// 与后端 ColdChainServiceImpl.ZONE_BOUNDS 保持一致
const ZONE_BOUNDS = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] }
const ZONE_LABELS = { COLD: '冷藏 0~4℃', FROZEN: '冷冻 ≤-18℃', NORMAL: '常温', AMBIENT: '常温' }
const ZONE_TYPES = { COLD: 'primary', FROZEN: 'info', NORMAL: '', AMBIENT: '' }

const loading = ref(true)
const probes = ref([])
const selectedId = ref(null)
const chartRef = ref(null)
const mqttState = ref('connecting') // connecting / connected / closed
let chart = null
let client = null

const selectedName = computed(() => probes.value.find((p) => p.id === selectedId.value)?.name || '')

const selectedZoneLabel = computed(() => {
  const p = probes.value.find((x) => x.id === selectedId.value)
  return p ? zoneLabel(p.zone) : ''
})

// 「注入超温」防连点：进行中的商品 id 集合（避免重复注入垃圾 WARN 记录）
const breaching = ref(new Set())

const mqttTag = computed(() => {
  if (mqttState.value === 'connected') return { type: 'success', text: '已连接 · 实时接收', dot: 'dot-ok' }
  if (mqttState.value === 'connecting') return { type: 'warning', text: '连接中 / 重连中', dot: 'dot-wait' }
  return { type: 'info', text: '未连接', dot: 'dot-off' }
})

function zoneOf(p) {
  if (p.tempZone) return String(p.tempZone).toUpperCase()
  if (p.freshnessLevel === 'FROZEN') return 'FROZEN'
  if (p.freshnessLevel === 'COLD') return 'COLD'
  return 'NORMAL'
}
function zoneLabel(z) {
  return ZONE_LABELS[z] || '常温'
}
function zoneType(z) {
  return ZONE_TYPES[z] || ''
}

function selectProbe(p) {
  selectedId.value = p.id
  renderChart()
}

function sparkPoints(p) {
  const hist = p.history
  if (!hist.length) return ''
  const vals = hist.map((h) => h.t)
  const min = Math.min(...vals)
  const max = Math.max(...vals)
  const span = max - min || 1
  return hist
    .map((h, i) => {
      const x = (i / Math.max(1, hist.length - 1)) * 120
      const y = 30 - ((h.t - min) / span) * 26 - 2
      return `${x.toFixed(1)},${y.toFixed(1)}`
    })
    .join(' ')
}

async function load() {
  loading.value = true
  try {
    const res = await merchantProducts({ size: 100 })
    const list = (res.data?.records || []).filter((p) => p.coldChainRequired === 1)
    probes.value = list.map((p) => ({
      id: p.id,
      name: p.name,
      zone: zoneOf(p),
      temp: null,
      history: [],
      warn: false,
      warned: false,
      lastTime: ''
    }))
    await Promise.all(probes.value.map(loadHistory))
    if (probes.value.length) selectedId.value = probes.value[0].id
    await nextTick()
    renderChart()
  } finally {
    loading.value = false
  }
}

async function loadHistory(p) {
  try {
    const r = await coldChainTemperature(p.id)
    const recs = (r.data || []).slice().reverse() // 接口倒序 → 正序
    p.history = recs.map((x) => ({
      t: Number(x.temp),
      time: (x.recordedAt || '').slice(11, 19)
    }))
    const last = recs[recs.length - 1]
    if (last) {
      p.temp = Number(last.temp)
      p.lastTime = (last.recordedAt || '').slice(11, 19)
      p.warn = last.status === 'WARN'
      p.warned = p.warn
    }
  } catch (e) {
    // 单个商品历史拉取失败不影响其他
  }
}

function connectMqtt() {
  mqttState.value = 'connecting'
  client = mqtt.connect(MQTT_URL, {
    clientId: 'fresh-cc-' + Math.random().toString(16).slice(2, 10),
    clean: true,
    keepalive: 60,
    reconnectPeriod: 5000,
    connectTimeout: 8000
  })
  client.on('connect', () => {
    mqttState.value = 'connected'
    client.subscribe(TOPIC, { qos: 0 }, (err) => {
      if (err) ElMessage.warning('实时温度订阅中断，正在自动重连')
    })
  })
  client.on('reconnect', () => {
    mqttState.value = 'connecting'
  })
  client.on('close', () => {
    mqttState.value = 'closed'
  })
  client.on('error', (e) => {
    console.warn('[cold-chain] mqtt error:', e?.message || e)
  })
  client.on('message', onMqttMessage)
}

function onMqttMessage(topic, payload) {
  try {
    const text = typeof payload === 'string' ? payload : new TextDecoder().decode(payload)
    const d = JSON.parse(text)
    const p = probes.value.find((x) => x.id === d.productId)
    if (!p || typeof d.temp !== 'number') return
    const t = Math.round(d.temp * 10) / 10
    p.temp = t
    p.history.push({ t, time: new Date().toLocaleTimeString('zh-CN', { hour12: false }) })
    if (p.history.length > MAX_POINTS) p.history.shift()
    p.lastTime = p.history[p.history.length - 1].time
    const bounds = ZONE_BOUNDS[p.zone]
    p.warn = bounds ? t < bounds[0] || t > bounds[1] : false
    if (p.warn && !p.warned) {
      p.warned = true
      ElMessage.warning(
        `「${p.name}」超温 ${t}℃（${zoneLabel(p.zone)} 合规 ${bounds[0]}~${bounds[1]}℃），发货将被拦截`
      )
    }
    if (!p.warn) p.warned = false
    if (selectedId.value === p.id) renderChart()
  } catch (e) {
    // 忽略非 JSON / 非本店商品消息
  }
}

async function injectBreach(p) {
  if (breaching.value.has(p.id)) return
  breaching.value.add(p.id)
  try {
    await coldChainSimulateBreach(p.id)
    ElMessage.warning(`已添加「${p.name}」的超温测试记录，该商品下次发货将被冷链校验阻止`)
    await loadHistory(p)
    if (selectedId.value === p.id) renderChart()
  } catch (e) {
    // 接口已有错误提示
  } finally {
    breaching.value.delete(p.id)
  }
}

function renderChart() {
  const p = probes.value.find((x) => x.id === selectedId.value)
  if (!chartRef.value) return
  if (!chart) chart = initBrandChart(chartRef.value)
  const bounds = p ? ZONE_BOUNDS[p.zone] : null
  chart.setOption(
    {
      tooltip: { trigger: 'axis', valueFormatter: (v) => (v == null ? '-' : v + ' ℃') },
      grid: { left: 50, right: 30, top: 40, bottom: 40 },
      xAxis: {
        type: 'category',
        data: p ? p.history.map((h) => h.time) : [],
        boundaryGap: false
      },
      yAxis: {
        type: 'value',
        name: '温度(℃)',
        scale: true,
        // 关键：把温区合规上下限包进轴范围，否则 markLine 虚线在数据范围外会被裁掉
        ...(bounds
          ? {
              min: (v) => Math.min(v.min, bounds[0]) - (bounds[1] - bounds[0]) * 0.06,
              max: (v) => Math.max(v.max, bounds[1]) + (bounds[1] - bounds[0]) * 0.06
            }
          : {})
      },
      series: [
        {
          name: p ? p.name : '',
          type: 'line',
          data: p ? p.history.map((h) => h.t) : [],
          smooth: true,
          symbol: 'circle',
          symbolSize: 5,
          itemStyle: { color: p && p.warn ? STATUS.danger : STATUS.success },
          lineStyle: { width: 2.5 },
          areaStyle: { color: p && p.warn ? ALPHA.dangerArea : ALPHA.successArea },
          markLine: bounds
            ? {
                silent: true,
                symbol: 'none',
                data: [
                  {
                    yAxis: bounds[0],
                    lineStyle: { color: STATUS.warning, type: 'dashed' },
                    label: { formatter: `合规下限 ${bounds[0]}℃` }
                  },
                  {
                    yAxis: bounds[1],
                    lineStyle: { color: STATUS.warning, type: 'dashed' },
                    label: { formatter: `合规上限 ${bounds[1]}℃` }
                  }
                ]
              }
            : undefined
        }
      ]
    },
    { notMerge: true }
  )
}

onMounted(async () => {
  await load()
  connectMqtt()
})

onBeforeUnmount(() => {
  if (client) {
    try {
      client.end(true)
    } catch (e) {
      // ignore
    }
    client = null
  }
  if (chart) {
    chart.dispose()
    chart = null
  }
})
</script>

<style scoped>
.cc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.cc-title {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-1);
}
.cc-sub {
  font-size: var(--fs-xs);
  font-weight: 400;
  color: var(--text-4);
}
.cc-head-right {
  display: flex;
  align-items: center;
  gap: 10px;
}
.cc-broker {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.dot {
  display: inline-block;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  margin-right: 5px;
  vertical-align: middle;
}
.dot-ok {
  background: var(--brand-green);
}
.dot-wait {
  background: var(--brand-accent-text);
}
.dot-off {
  background: var(--text-4);
}
/* MQTT 已连接：脉冲外环（transform/opacity 动画，reduced-motion 降级） */
.dot-pulse {
  position: relative;
}
.dot-pulse::after {
  content: '';
  position: absolute;
  inset: -3px;
  border-radius: 50%;
  border: 1.5px solid var(--brand-green);
  animation: dot-pulse 1.6s cubic-bezier(0.25, 1, 0.5, 1) infinite;
}
@keyframes dot-pulse {
  0% {
    transform: scale(0.6);
    opacity: 0.8;
  }
  100% {
    transform: scale(1.9);
    opacity: 0;
  }
}
@media (prefers-reduced-motion: reduce) {
  .dot-pulse::after {
    animation: none;
  }
}
/* 空状态：演示引导（渐进式披露） */
.cc-empty {
  padding: 34px 24px 30px;
  text-align: center;
}
.cc-empty-icon {
  font-size: 38px;
  line-height: 1;
}
.cc-empty-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-1);
  margin: 12px 0 12px;
}
.cc-empty-steps {
  display: inline-block;
  text-align: left;
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 2.1;
  margin: 0;
  padding-left: 22px;
}
.cc-empty-steps code {
  background: var(--brand-green-tint);
  border-radius: 4px;
  padding: 1px 6px;
  font-size: var(--fs-xs);
  color: var(--text-1);
}
.probe-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(210px, 1fr));
  gap: 14px;
}
.probe-card {
  position: relative;
  overflow: hidden;
  border: 1px solid var(--border-1);
  border-radius: 12px;
  padding: 14px 16px;
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s;
  background: var(--bg-card);
}
.probe-card:hover {
  border-color: var(--teal-border);
  box-shadow: 0 2px 10px rgba(13, 148, 136, 0.12);
}
.probe-card.probe-active {
  border-color: var(--teal-600);
}
.probe-card.probe-warn {
  border-color: var(--red-border);
  background: var(--red-tint);
}
/* 超温：左侧色条 + 文字标签（不只靠颜色传达状态） */
.probe-card.probe-warn::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
  background: var(--brand-price);
}
.probe-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.probe-name {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.probe-temp {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.2;
  margin-top: 6px;
}
.probe-temp small {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-4);
  margin-left: 2px;
}
.probe-temp.temp-warn {
  color: var(--brand-price);
}
.warn-flag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--brand-price);
  color: var(--text-invert);
  font-size: 11px;
  font-weight: 600;
  vertical-align: 5px;
}
.spark {
  width: 100%;
  height: 32px;
  display: block;
  margin: 4px 0 2px;
}
.probe-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.probe-time {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.cc-chart-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.cc-chart-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.cc-chart-foot {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.chart {
  height: 196px;
}
.num {
  font-variant-numeric: tabular-nums;
}
</style>
