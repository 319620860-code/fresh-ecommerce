<template>
  <div class="merchant-dashboard">
    <!-- 分层页签：经营看板（默认） / 销售趋势 / 配送设置，避免七个区段纵向堆叠整页下拉 -->
    <el-tabs v-model="dashTab" class="dash-tabs">
      <el-tab-pane label="经营看板" name="overview">
        <!-- 经营指标加载失败：错误态独立展示并提供重试，不与「数据为 0」的空态混淆 -->
        <el-alert
          v-if="overviewError"
          class="dash-error"
          type="error"
          :closable="false"
          show-icon
          :title="`经营数据加载失败：${overviewError}`"
        >
          <el-button link type="primary" @click="loadOverview">重新加载</el-button>
        </el-alert>

        <!-- 五项经营指标：客单价 / 临期货值 / 待发货 / 损耗率 / 呆滞库存（口径与管理端一致） -->
        <div class="metric-grid">
          <el-card shadow="hover" class="metric-card">
            <div class="metric-label">
              客单价（元）
              <el-tooltip placement="top">
                <span class="q-mark">?</span>
                <template #content>
                  今日净销售额 ÷ 今日有效支付订单数（排除取消与未支付，按支付时间归属今日）；分母为 0 时显示「—」
                </template>
              </el-tooltip>
            </div>
            <div class="metric-value money tabular-nums">{{ dashMoney(overview.todayAvgOrderValue) }}</div>
            <div class="metric-sub">今日有效支付 {{ dashInt(overview.todayPaidOrders) }} 单</div>
          </el-card>
          <el-card shadow="hover" class="metric-card">
            <div class="metric-label">
              临期货值（元）
              <el-tooltip placement="top">
                <span class="q-mark">?</span>
                <template #content>
                  可售且 3 天内到期批次（D-3）的可用量 × 采购单价之和
                </template>
              </el-tooltip>
            </div>
            <div class="metric-value money tabular-nums">{{ dashMoney(overview.nearExpiryValue) }}</div>
            <div class="metric-sub">D-3 临期批次的可用量 × 采购单价</div>
          </el-card>
          <el-card shadow="hover" class="metric-card clickable" @click="$router.push('/merchant/orders?status=PAID')">
            <div class="metric-label">
              待发货
              <el-tooltip placement="top">
                <span class="q-mark">?</span>
                <template #content>订单状态为已支付（PAID）且尚未发货的单量</template>
              </el-tooltip>
            </div>
            <div class="metric-value tabular-nums">{{ dashInt(overview.pendingShipment) }}<span class="metric-unit">单</span></div>
            <div class="metric-sub">已付款待出库 ›</div>
          </el-card>
          <el-card shadow="hover" class="metric-card">
            <div class="metric-label">
              损耗率
              <el-tooltip placement="top">
                <span class="q-mark">?</span>
                <template #content>
                  近 30 天过期报废（EXPIRE）+ 人工损耗（DAMAGE）流水的成本金额 ÷ 同期采购入库流水成本金额；采购金额为 0 时显示「—」
                </template>
              </el-tooltip>
            </div>
            <div class="metric-value tabular-nums">{{ dashPct(overview.lossRate) }}</div>
            <div class="metric-sub">
              损耗 ¥{{ dashMoney(overview.lossAmount) }} / 采购 ¥{{ dashMoney(overview.purchaseAmount) }}
            </div>
          </el-card>
          <el-card shadow="hover" class="metric-card clickable" @click="$router.push('/merchant/stock-alerts')">
            <div class="metric-label">
              呆滞库存
              <el-tooltip placement="top">
                <span class="q-mark">?</span>
                <template #content>
                  库存 &gt; 0 且近 30 天没有任何销售出库流水的商品数；货值 = 这些商品的库存 × 成本价
                </template>
              </el-tooltip>
            </div>
            <div class="metric-value tabular-nums">{{ dashInt(overview.slowMovingSkuCount) }}<span class="metric-unit">个</span></div>
            <div class="metric-sub">占用货值 ¥{{ dashMoney(overview.slowMovingStockValue) }}</div>
          </el-card>
        </div>

        <!-- 今日订单速览：支付时间 + 净额口径，与上方指标同源 -->
        <el-card shadow="never" class="today-card">
          <div class="today-head">
            <span class="today-title">今日订单速览</span>
            <span class="today-note">口径：有效支付（不含取消/未支付），金额为净额</span>
            <el-button text type="primary" size="small" @click="$router.push('/merchant/orders')">
              查看全部订单 <el-icon :size="12"><ArrowRight /></el-icon>
            </el-button>
          </div>
          <div class="today-grid">
            <div class="today-item">
              <div class="today-num tabular-nums">{{ dashInt(overview.todayPaidOrders) }}</div>
              <div class="today-label">有效支付单量</div>
            </div>
            <div class="today-item">
              <div class="today-num money tabular-nums">¥{{ dashMoney(overview.todayNetSales) }}</div>
              <div class="today-label">净销售额</div>
            </div>
            <div class="today-item">
              <div class="today-num money tabular-nums">{{ dashMoney(overview.todayAvgOrderValue) }}</div>
              <div class="today-label">客单价（元）</div>
            </div>
            <div class="today-item">
              <div class="today-num tabular-nums">{{ dashInt(overview.pendingShipment) }}</div>
              <div class="today-label">待发货（实时）</div>
            </div>
          </div>
        </el-card>

        <!-- P1 店仓供应 + 批次新鲜度：门店即前置仓，可售供给与批次保质期结构 -->
        <el-row :gutter="16" class="dash-row">
          <el-col :span="12">
            <el-card shadow="never" class="storehouse-card">
              <template #header>
                <div class="ia-head">
                  <span>店仓供应</span>
                  <span class="ia-sub">门店即前置仓：可售供给与配送覆盖</span>
                </div>
              </template>
              <div v-if="shopStock.error" class="sh-error">
                店仓数据加载失败
                <el-button link type="primary" size="small" @click="loadShopStock">重试</el-button>
              </div>
              <template v-else>
                <div class="sh-grid">
                  <div class="sh-item">
                    <div class="sh-num tabular-nums">{{ shopStock.sellableSku }}</div>
                    <div class="sh-label">可售 SKU</div>
                  </div>
                  <div class="sh-item">
                    <div class="sh-num tabular-nums">{{ shopStock.sellableQty }}</div>
                    <div class="sh-label">可售件数</div>
                  </div>
                  <div class="sh-item">
                    <div class="sh-num money tabular-nums">¥{{ dashMoney(shopStock.sellableValue) }}</div>
                    <div class="sh-label">可售货值（成本价）</div>
                  </div>
                  <div class="sh-item">
                    <div class="sh-num tabular-nums">{{ shopStock.coverRadius }}<span class="metric-unit">km</span></div>
                    <div class="sh-label">配送覆盖半径</div>
                  </div>
                </div>
                <div class="sh-foot">
                  可售批次 {{ shopStock.sellableBatches }} 个 · D-3 临期批次
                  <b class="warn">{{ shopStock.nearExpiryBatches }}</b> 个
                  <el-button link type="primary" size="small" @click="$router.push('/merchant/purchases')">
                    去批次视图 ›
                  </el-button>
                </div>
              </template>
            </el-card>
          </el-col>
          <el-col :span="12">
            <el-card shadow="never">
              <template #header>
                <div class="ia-head">
                  <span>批次新鲜度分布</span>
                  <span class="ia-sub">已入库批次按剩余保质期分桶</span>
                </div>
              </template>
              <div v-if="freshness.error" class="sh-error">
                批次数据加载失败
                <el-button link type="primary" size="small" @click="loadShopStock">重试</el-button>
              </div>
              <template v-else>
                <div class="fresh-legend">
                  <span class="fresh-item"><i class="fresh-dot danger"></i>D-3 内 <b>{{ freshness.d3 }}</b></span>
                  <span class="fresh-item"><i class="fresh-dot warn"></i>D-4~7 <b>{{ freshness.d7 }}</b></span>
                  <span class="fresh-item"><i class="fresh-dot good"></i>7 天以上 <b>{{ freshness.normal }}</b></span>
                  <span class="fresh-item"><i class="fresh-dot info"></i>无到期日 <b>{{ freshness.unknown }}</b></span>
                </div>
                <div class="fresh-bar" v-if="freshness.total">
                  <i class="fresh-seg danger" :style="{ width: freshPct('d3') + '%' }"></i>
                  <i class="fresh-seg warn" :style="{ width: freshPct('d7') + '%' }"></i>
                  <i class="fresh-seg good" :style="{ width: freshPct('normal') + '%' }"></i>
                  <i class="fresh-seg info" :style="{ width: freshPct('unknown') + '%' }"></i>
                </div>
                <div v-else class="fresh-empty">暂无已入库批次，先去采购入库后可查看保质期结构</div>
                <div class="sh-foot">
                  共 {{ freshness.total }} 个在库批次 · 剩余量 {{ freshness.remaining }} 件
                </div>
              </template>
            </el-card>
          </el-col>
        </el-row>

        <!-- 损耗顾问简报：临期风险聚合，直连损耗治理闭环 -->
        <el-row :gutter="16" class="dash-row">
          <el-col :span="24">
            <el-card shadow="never" header="损耗顾问简报">
              <div v-if="lossBrief.summary" class="loss-summary">{{ lossBrief.summary }}</div>
              <div v-if="lossBrief.totals" class="loss-totals">
                <span>风险商品 <b>{{ lossBrief.totals.riskProducts }}</b> 件</span>
                <span>在险货值（损耗简报口径，不含顶部临期货值） <b>¥{{ formatMoney(lossBrief.totals.valueAtRisk) }}</b></span>
                <span>预计回收 <b class="good">¥{{ formatMoney(lossBrief.totals.expectedRecovery) }}</b></span>
                <span>残留风险 <b class="warn">¥{{ formatMoney(lossBrief.totals.expectedLossWithPlan) }}</b></span>
              </div>
              <div v-if="lossBrief.tips && lossBrief.tips.length" class="loss-tips">
                <div v-for="(t, i) in lossBrief.tips" :key="i">· {{ t }}</div>
              </div>
              <div v-if="lossBrief.actions && lossBrief.actions.length" class="loss-actions">
                <el-tag
                  v-for="a in lossBrief.actions"
                  :key="a.productId"
                  size="small"
                  effect="plain"
                  round
                  >{{ a.productName }}（{{ a.daysToExpiry }} 天 · 建议
                  {{ Math.round(a.suggestRate * 100) / 10 }} 折）</el-tag
                >
              </div>
              <el-button text type="primary" @click="$router.push('/merchant/dynamic-pricing')"
                >去动态定价采纳 ›</el-button
              >
            </el-card>
          </el-col>
        </el-row>

        <el-row :gutter="16" class="dash-row">
          <!-- 履约 SLA（近 30 天）：按时率 / 迟到 / 在途超时 / 冷链按时率 -->
          <el-col :span="12">
            <el-card shadow="never" header="履约时效（近 30 天）">
              <el-row :gutter="16">
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num" :class="sla.onTimeRate == null ? '' : sla.onTimeRate >= 90 ? 'good' : 'warn'">{{ dashPct(sla.onTimeRate) }}</div>
                    <div class="sla-label">按时率</div>
                  </div>
                </el-col>
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num danger">{{ sla.lateOrders }}</div>
                    <div class="sla-label">迟到订单</div>
                  </div>
                </el-col>
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num warn">{{ sla.atRiskOrders }}</div>
                    <div class="sla-label">在途超时</div>
                  </div>
                </el-col>
                <el-col :span="6">
                  <div class="sla-item">
                    <div
                      class="sla-num"
                      :class="sla.coldChainOnTimeRate == null ? '' : sla.coldChainOnTimeRate >= 90 ? 'good' : 'warn'"
                    >
                      {{ dashPct(sla.coldChainOnTimeRate) }}
                    </div>
                    <div class="sla-label">冷链按时率（{{ sla.coldChainOrders }} 单）</div>
                  </div>
                </el-col>
              </el-row>
              <div
                class="sla-alert-line"
                v-if="slaPending > 0"
                style="cursor: pointer"
                @click="$router.push('/merchant/sla-alerts')"
              >
                <el-icon><WarningFilled /></el-icon> 待处理超时告警 <b>{{ slaPending }}</b> 条（点击查看并处理，
                系统每 5 分钟自动扫描在途超时订单）
              </div>
              <div class="sla-half" v-if="sla.halfHourOrders">
                半小时达按时率
                <b :class="sla.halfHourOnTimeRate == null ? '' : sla.halfHourOnTimeRate >= 90 ? 'good' : 'warn'">
                  {{ dashPct(sla.halfHourOnTimeRate) }}
                </b>
                （{{ sla.halfHourOnTimeOrders }} / {{ sla.halfHourOrders }} 单<template v-if="sla.halfHourOnTimeRate == null">
                  · 暂无已送达样本</template>）
              </div>
              <div class="sla-empty" v-if="sla.onTimeRate == null">
                近 {{ sla.windowDays }} 天暂无已送达订单样本：按时率与冷链按时率按「—」展示，不按满分计
              </div>
              <div class="sla-foot">
                迟到订单平均延迟 {{ sla.avgDelayMinutes }} 分钟 · 统计口径：近 {{ sla.windowDays }} 天已发货订单（按预计送达时间判定）
                <el-button link type="primary" size="small" @click="$router.push('/merchant/sla-alerts')"
                  >告警明细 ›</el-button
                >
              </div>
            </el-card>
          </el-col>
          <!-- 图片质量巡检（维度7）：尺寸 / 比例 / 体积 / 可读性 -->
          <el-col :span="12">
            <el-card shadow="never">
              <template #header>
                <div class="ia-head">
                  <span>图片质量巡检</span>
                  <span class="ia-sub">主图规范：≥300px、建议 1:1、≤1MB</span>
                </div>
              </template>
              <div class="ia-body">
                <div class="ia-stat">
                  <span class="sla-num" :class="imageAudit.passRate >= 90 ? 'good' : 'warn'">{{ imageAudit.passRate }}%</span>
                  <span class="ia-label">合规率（{{ imageAudit.passed }}/{{ imageAudit.total }}）</span>
                </div>
                <div class="ia-issues" v-if="imageAudit.issues && imageAudit.issues.length">
                  <el-tag
                    v-for="it in imageAudit.issues.slice(0, 4)"
                    :key="it.productId"
                    size="small"
                    type="warning"
                    effect="plain"
                    round
                    class="ia-issue-tag"
                    @click="goFixImage(it)"
                  >
                    {{ it.productName }}：{{ it.problems.join('、') }}
                  </el-tag>
                  <span v-if="imageAudit.issues.length > 4" class="ia-more">等 {{ imageAudit.issues.length }} 项待优化</span>
                  <span class="ia-hint">点击问题项前往商品管理换图；平台可能对不合规图片下发整改提醒</span>
                </div>
                <div v-else class="ia-ok"><el-icon><CircleCheckFilled /></el-icon> 全部商品图符合规范</div>
              </div>
            </el-card>
          </el-col>
        </el-row>

        <el-row :gutter="16" class="dash-row">
          <!-- 订单状态分布（原独立整行卡片，移至原消息通知位置） -->
          <el-col :span="12">
            <el-card shadow="never" class="status-card">
              <template #header>
                <div class="status-head">
                  <span>订单状态分布</span>
                  <span class="status-total">共 {{ statusTotal }} 单</span>
                </div>
              </template>
              <div class="status-fill">
                <div class="status-table-wrap">
                  <el-table
                    :data="statusRows"
                    size="small"
                    height="100%"
                    :row-class-name="statusRowClass"
                    @row-click="onStatusRowClick"
                  >
                    <el-table-column label="状态" min-width="104">
                      <template #default="{ row }">
                        <span class="status-dot" :style="{ background: row.dot }"></span>
                        <span>{{ row.statusText }}</span>
                      </template>
                    </el-table-column>
                    <el-table-column prop="count" label="数量" width="60" align="center" />
                    <el-table-column label="占比" min-width="118">
                      <template #default="{ row }">
                        <div class="status-bar-wrap">
                          <span class="status-bar">
                            <i class="status-bar-fill" :style="{ width: row.ratio + '%', background: row.dot }"></i>
                          </span>
                          <span class="status-ratio">{{ row.ratio }}%</span>
                        </div>
                      </template>
                    </el-table-column>
                    <el-table-column label="" width="64" align="right">
                      <template #default="{ row }">
                        <span v-if="row.to" class="status-go">查看 <el-icon :size="12"><ArrowRight /></el-icon></span>
                        <span v-else class="status-none">—</span>
                      </template>
                    </el-table-column>
                  </el-table>
                </div>
                <div class="status-foot">
                  <span class="status-foot-sum">进行中 <b>{{ activeCount }}</b> 单 · 已完成 <b>{{ doneCount }}</b> 单</span>
                  <el-button text type="primary" size="small" @click="goAllOrders">
                    查看全部订单 <el-icon :size="12"><ArrowRight /></el-icon>
                  </el-button>
                </div>
              </div>
            </el-card>
          </el-col>
          <!-- 待办提醒：每项都是一个可跳转的处理入口 -->
          <el-col :span="12">
            <el-card shadow="never" class="todo-card">
              <template #header>
                <div class="todo-head">
                  <span>待办提醒</span>
                  <span class="todo-badge" :class="todoPendingCount ? 'is-pending' : 'is-clear'">
                    <el-icon v-if="!todoPendingCount"><CircleCheckFilled /></el-icon>
                    {{ todoPendingCount ? `${todoPendingCount} 项待处理` : '全部已处理' }}
                  </span>
                </div>
              </template>
              <ul class="todo-list">
                <li
                  v-for="t in todoItems"
                  :key="t.key"
                  class="todo-item"
                  :class="[`tone-${t.tone}`, { 'is-empty': !t.count }]"
                  role="link"
                  tabindex="0"
                  @click="goTodo(t)"
                  @keyup.enter="goTodo(t)"
                >
                  <span class="todo-ico"><el-icon :size="16"><component :is="t.icon" /></el-icon></span>
                  <span class="todo-main">
                    <span class="todo-label">{{ t.label }}</span>
                    <span class="todo-desc">{{ t.desc }}</span>
                  </span>
                  <span class="todo-count">{{ t.count }}</span>
                  <span class="todo-go">{{ t.count ? t.action : '查看' }} <el-icon :size="12"><ArrowRight /></el-icon></span>
                </li>
              </ul>
            </el-card>
          </el-col>
        </el-row>
      </el-tab-pane>

      <el-tab-pane label="销售趋势" name="trend">
        <el-card shadow="never" header="销售趋势">
          <div class="trend-toolbar">
            <el-radio-group v-model="days" @change="loadTrend">
              <el-radio-button :value="7">近 7 天</el-radio-button>
              <el-radio-button :value="30">近 30 天</el-radio-button>
            </el-radio-group>
          </div>
          <div ref="chartRef" class="trend-chart"></div>
        </el-card>

        <!-- 站外渠道读数：链接带 ?src= 进店产生的订单按渠道分组（可投放性的落点，口径与全店统计一致） -->
        <el-card shadow="never" header="站外渠道读数" class="traffic-card">
          <div class="trend-toolbar">
            <el-radio-group v-model="trafficDays" @change="loadTraffic">
              <el-radio-button :value="7">近 7 天</el-radio-button>
              <el-radio-button :value="30">近 30 天</el-radio-button>
            </el-radio-group>
            <span class="traffic-sum">合计 <b>{{ traffic.totalOrders }}</b> 单 · 实付 <b>¥{{ Number(traffic.totalAmount || 0).toFixed(2) }}</b></span>
          </div>
          <el-table :data="traffic.rows" size="small" empty-text="所选窗口内没有带渠道标记的成交">
            <el-table-column label="渠道" min-width="170">
              <template #default="{ row }">
                <el-tag v-if="row.trafficSource === '(direct)'" size="small" type="info" effect="plain">自然流量 / 历史单</el-tag>
                <el-tooltip
                  v-else
                  content="来自分享 / 投放链接的渠道标记（src 参数），由外部链接自定义，非系统枚举，原样展示"
                  placement="top"
                >
                  <span class="traffic-code">{{ row.trafficSource }}</span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column prop="orderCount" label="成交单数" width="110" align="center" />
            <el-table-column label="实付金额" width="140" align="right">
              <template #default="{ row }">¥{{ Number(row.payAmount || 0).toFixed(2) }}</template>
            </el-table-column>
            <el-table-column label="金额占比" min-width="140">
              <template #default="{ row }">{{ trafficRatio(row) }}%</template>
            </el-table-column>
          </el-table>
          <div class="traffic-foot">
            口径：只算已支付及以上订单、金额取实付；分享/投放链接带 <code>?src=渠道码</code> 进店下的单才计入渠道，其余归自然流量桶。
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="配送设置" name="delivery">
        <!-- 半小时达设置（门店覆盖区订单支付后自动拣货配送） -->
        <el-card shadow="never">
          <template #header><el-icon><Zap /></el-icon> 半小时达设置</template>
          <el-form label-width="110px" style="max-width: 460px">
            <el-form-item label="开通半小时达">
              <el-switch v-model="halfHourForm.halfHourEnabled" />
              <span class="half-hour-tip">开启后，收货地址在「门店覆盖区」且处于营业时段的订单，支付即自动拣货配送</span>
            </el-form-item>
            <el-form-item label="营业时段">
              <el-time-picker
                v-model="halfHourForm.businessStart"
                placeholder="开始时间"
                format="HH:mm"
                value-format="HH:mm"
                style="width: 130px"
              />
              <span style="margin: 0 8px">至</span>
              <el-time-picker
                v-model="halfHourForm.businessEnd"
                placeholder="结束时间"
                format="HH:mm"
                value-format="HH:mm"
                style="width: 130px"
              />
            </el-form-item>
            <el-form-item label="配送运力">
              <el-radio-group v-model="halfHourForm.deliveryChannel">
                <el-radio value="PLATFORM">平台运力（推荐）</el-radio>
                <el-radio value="SELF">门店协作运力</el-radio>
              </el-radio-group>
              <span class="half-hour-tip">
                平台运力：订单自动发单给第三方配送平台（骑手接单/取货/送达全程由平台推进，无需商家操作）；
                平台运力不可用时自动转门店协作运力（平台调度兜底）。门店协作运力：由本店骑手就近承接，统一纳入平台调度。
              </span>
              <!-- 实时状态提示：当前已生效通道 + 接入的平台供应商 + 平台可用性（与上方待保存的 radio 区分） -->
              <div class="delivery-status-hint">
                <el-tag
                  :type="halfHourSaved.deliveryChannel === 'PLATFORM' ? 'primary' : 'success'"
                  size="small"
                  effect="dark"
                  round
                  >当前生效：{{ halfHourSaved.deliveryChannel === 'PLATFORM' ? `平台运力·${platformProviderName}` : '门店协作运力' }}</el-tag
                >
                <el-tag
                  :type="platformOnline ? 'success' : 'info'"
                  size="small"
                  effect="plain"
                  round
                  >{{ platformProviderName }}（{{ platformProviderMode }}）{{ platformOnline ? '在线' : '离线' }}</el-tag
                >
                <span v-if="platformOnline && platformTodayDispatched !== null" class="status-note"
                  >今日已发单 {{ platformTodayDispatched }} 单</span
                >
                <span v-if="!platformOnline" class="status-note">（平台离线，新订单已自动转门店协作运力兜底）</span>
                <span v-if="halfHourDirty" class="status-note">（已修改未保存，上方为待生效值）</span>
              </div>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="savingHalfHour" :disabled="!halfHourDirty" @click="saveHalfHour">
                保存设置
              </el-button>
              <el-button :disabled="!halfHourDirty || savingHalfHour" @click="resetHalfHour">撤销更改</el-button>
              <el-tag v-if="halfHourDirty" size="small" type="warning" effect="plain" class="dirty-tag">
                有未保存的更改
              </el-tag>
            </el-form-item>
          </el-form>
        </el-card>

        <!-- 门店协作运力：按并单容量承载多单，下单占用、完成/取消/全额退款释放 -->
        <el-card shadow="never" class="capacity-card">
          <template #header>
            <div class="cap-head">
              <span class="cap-title"><el-icon><Van /></el-icon> 门店协作运力</span>
              <span class="cap-summary" :class="{ 'is-saturated': capacitySaturated }">
                可派 {{ capacity.idle }} / {{ capacity.total }} 人 · 在途 {{ capacity.inFlightOrders }} /
                {{ capacity.totalCapacity }} 单 · 剩余容量 {{ capacity.freeCapacity }}
                <template v-if="capacitySaturated">（无可派运力，新订单暂不挂骑手）</template>
              </span>
              <el-button text type="primary" size="small" :loading="capacityLoading" @click="loadCapacity">刷新运力</el-button>
            </div>
          </template>
          <el-alert
            v-if="capacity.degradeReason"
            class="cap-degrade"
            type="warning"
            :closable="false"
            show-icon
            :title="`最近一单未挂骑手：${capacity.degradeReason}`"
          />
          <el-table :data="capacity.riders" size="small" empty-text="本店暂无门店协作运力记录">
            <el-table-column prop="name" label="骑手" width="120" />
            <el-table-column prop="phone" label="联系电话" width="140" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="riderStatusType(row.status)" effect="light">
                  {{ riderStatusText(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="在途/上限" width="110" align="center">
              <template #default="{ row }">
                <span :class="{ 'cap-full': row.headroom <= 0 }">{{ row.activeOrders }} / {{ row.maxLoad }}</span>
              </template>
            </el-table-column>
            <el-table-column label="服务半径" width="100" align="center">
              <template #default="{ row }">{{ Number(row.serviceRadiusKm || 3).toFixed(1) }} km</template>
            </el-table-column>
            <el-table-column label="最近待履约订单">
              <template #default="{ row }">
                <router-link
                  v-if="row.latestOrderNo"
                  class="cap-order"
                  :to="`/merchant/orders?orderNo=${row.latestOrderNo}`"
                >{{ row.latestOrderNo }}</router-link>
                <span v-else class="cap-none">—</span>
              </template>
            </el-table-column>
            <el-table-column label="坐标" width="180">
              <template #default="{ row }">
                <span v-if="row.latitude != null && row.longitude != null" class="cap-geo">
                  {{ Number(row.latitude).toFixed(4) }}, {{ Number(row.longitude).toFixed(4) }}
                </span>
                <span v-else class="cap-none">未上报</span>
              </template>
            </el-table-column>
          </el-table>
          <div class="cap-note">
            {{ capacity.note || '运力口径：在线骑手按并单容量承载，下单即占用，完成收货/取消/全额退款后释放；'
              + '派单依次要求在线、有余量、在服务半径内、赶得上承诺时间。' }}
          </div>
        </el-card>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, nextTick, onBeforeUnmount, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { initBrandChart } from '@/utils/echartsTheme'
import {
  merchantOverview,
  merchantSalesTrend,
  merchantTrafficSources,
  merchantFulfillmentSla,
  merchantImageAudit,
  merchantSlaPendingCount,
  deliverySettings,
  updateDeliverySettings,
  riderCapacity,
  merchantLossBrief,
  merchantProducts,
  purchaseBatches,
  merchantShopProfile
} from '@/api/merchant'
import { STATUS, STATUS_DOT } from '@/utils/brandPalette'

const overview = reactive({
  todayOrderCount: 0,
  todaySales: 0,
  totalProducts: 0,
  onSaleProducts: 0,
  lowStockCount: 0,
  pendingShipOrders: 0,
  statusCounts: {},
  // 经营指标（与管理端同口径，纯新增字段）
  todayPaidOrders: null,
  todayNetSales: null,
  todayAvgOrderValue: null,
  nearExpiryValue: null,
  pendingShipment: null,
  lossAmount: null,
  purchaseAmount: null,
  lossRate: null,
  slowMovingSkuCount: null,
  slowMovingStockValue: null,
  // 工作台待办计数
  pendingAfterSaleCount: null,
  pendingAlertCount: null,
  pendingExpiryAlertCount: null,
  pendingLowStockAlertCount: null
})
// 概览错误态：与「数据为 0」的空态分开处理
const overviewError = ref('')

// 履约 SLA（近 30 天）
const sla = reactive({
  windowDays: 30,
  totalOrders: 0,
  onTimeOrders: 0,
  lateOrders: 0,
  onTimeRate: null,
  atRiskOrders: 0,
  coldChainOrders: 0,
  coldChainOnTimeRate: null,
  avgDelayMinutes: 0,
  halfHourOrders: 0,
  halfHourOnTimeOrders: 0,
  halfHourOnTimeRate: null
})

// 图片质量巡检
const imageAudit = reactive({
  total: 0,
  passed: 0,
  failed: 0,
  passRate: 100,
  issues: []
})

// 待处理 SLA 超时告警数
const slaPending = ref(0)

/* ---------- 骑手运力（论文 4.4：并单容量 + 服务半径 + 时效可行性） ---------- */
const capacity = reactive({
  total: 0, idle: 0, busy: 0, inFlightOrders: 0,
  totalCapacity: 0, freeCapacity: 0, degradeReason: '', note: '', riders: []
})
const capacityLoading = ref(false)
const capacityLoaded = ref(false)
// 无可派运力 = 有可派运力记录但没有任何骑手「在线且仍有余量」；此时新订单不挂骑手，由平台调度兜底
const capacitySaturated = computed(() => capacity.total > 0 && capacity.idle === 0)

function riderStatusText(s) {
  // 三态与后端 RiderCapacity 枚举一一对应；「满载」不等于「已派单」，并单口径下未满载也可能已带单
  return s === 'IDLE' ? '可派' : s === 'DISPATCHED' ? '满载' : s === 'OFFLINE' ? '未上线' : (s || '未知')
}

function riderStatusType(s) {
  return s === 'IDLE' ? 'success' : s === 'OFFLINE' ? 'info' : 'warning'
}

async function loadCapacity() {
  capacityLoading.value = true
  try {
    const res = await riderCapacity()
    Object.assign(capacity, res.data || {})
    if (!Array.isArray(capacity.riders)) capacity.riders = []
    capacityLoaded.value = true
  } catch (e) {
    // 可选接口：异常时保持默认值，不影响看板其余数据
    ElMessage.warning('骑手运力加载失败，请稍后重试')
  } finally {
    capacityLoading.value = false
  }
}

const days = ref(7)
const chartRef = ref(null)
let chart = null
let trendLoaded = false

/* ---------- 页签：默认经营看板；销售趋势首次打开时才初始化图表（隐藏容器初始化会得到 0 宽） ---------- */
const route = useRoute()
// ?tab=delivery 用于待办「运力满载」条目直接跳到配送设置页签
const dashTab = ref(route.query.tab === 'delivery' ? 'delivery' : 'overview')
// 同页二次进入（已在看板时点待办「看运力」）：组件被复用，只在 setup 读一次 query
// 会导致页签不切换，故继续跟随 query 变化
watch(() => route.query.tab, (t) => {
  dashTab.value = t === 'delivery' ? 'delivery' : 'overview'
})
watch(dashTab, async (t) => {
  if (t !== 'trend') return
  await nextTick()
  if (!trendLoaded) {
    trendLoaded = true
    await loadTrend()
    loadTraffic()
  } else if (chart) {
    chart.resize()
  }
})

const statusTextMap = {
  CREATED: '待支付',
  PAID: '已支付',
  SHIPPED: '已发货',
  DELIVERED: '已收货',
  COMPLETED: '已完成',
  CANCELLED: '已取消'
}
// 订单管理页签：六态均可跳转（待支付/待发货/已发货/已收货/已完成/已取消）
const statusJumpMap = {
  CREATED: '/merchant/orders?status=CREATED',
  PAID: '/merchant/orders?status=PAID',
  SHIPPED: '/merchant/orders?status=SHIPPED',
  DELIVERED: '/merchant/orders?status=DELIVERED',
  COMPLETED: '/merchant/orders?status=COMPLETED',
  CANCELLED: '/merchant/orders?status=CANCELLED'
}
// 各状态色点：语义色表已登记在 utils/brandPalette 的 STATUS_DOT（页面不得即兴取色）
const statusRows = computed(() => {
  const entries = Object.entries(overview.statusCounts || {})
  const total = entries.reduce((s, [, v]) => s + (Number(v) || 0), 0)
  return entries.map(([k, v]) => {
    const c = Number(v) || 0
    return {
      key: k,
      statusText: statusTextMap[k] || k,
      count: c,
      ratio: total ? Math.round((c / total) * 100) : 0,
      dot: STATUS_DOT[k] || STATUS.info,
      to: statusJumpMap[k] || ''
    }
  })
})
const statusTotal = computed(() => statusRows.value.reduce((s, r) => s + r.count, 0))
// 脚注摘要：进行中（未完结）/ 已完成 单量，避免卡片底部留白
const ACTIVE_KEYS = ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED']
const activeCount = computed(() =>
  statusRows.value.filter((r) => ACTIVE_KEYS.includes(r.key)).reduce((s, r) => s + r.count, 0)
)
const doneCount = computed(() => {
  const r = statusRows.value.find((x) => x.key === 'COMPLETED')
  return r ? r.count : 0
})
function goAllOrders() {
  router.push('/merchant/orders')
}
function statusRowClass({ row }) {
  return row.to ? 'status-row-clickable' : ''
}
function onStatusRowClick(row) {
  if (row.to) router.push(row.to)
}

/* ---------- 待办提醒：五类待处理事项，逐条给出处置入口 ---------- */
const router = useRouter()
const todoItems = computed(() => [
  {
    key: 'ship',
    label: '待发货订单',
    desc: '已付款待出库，超时会影响履约时效',
    count: Number(overview.pendingShipment || 0),
    icon: 'Van',
    tone: 'green',
    action: '去发货',
    to: '/merchant/orders?status=PAID'
  },
  {
    key: 'aftersale',
    label: '待处理售后',
    desc: '用户举证待商家判定，超时将由平台兜底',
    count: Number(overview.pendingAfterSaleCount || 0),
    icon: 'Service',
    tone: 'danger',
    action: '去订单处理',
    to: '/merchant/orders'
  },
  {
    key: 'alert',
    label: '库存预警',
    desc: '低库存与临期预警合计，待补货或促销处置',
    count: Number(overview.pendingAlertCount || 0),
    icon: 'Bell',
    tone: 'amber',
    action: '去处置',
    to: '/merchant/stock-alerts'
  },
  {
    key: 'lowstock',
    label: '低库存商品',
    desc: '低于安全库存，需补货或折扣清仓',
    count: Number(overview.pendingLowStockAlertCount || 0),
    icon: 'Goods',
    tone: 'amber',
    action: '去补货',
    to: '/merchant/stock-alerts'
  },
  {
    key: 'expiry',
    label: '临期预警',
    desc: '批次临近到期，建议动态定价清货',
    count: Number(overview.pendingExpiryAlertCount || 0),
    icon: 'AlarmClock',
    tone: 'danger',
    action: '去处理',
    to: '/merchant/dynamic-pricing'
  }
])
const todoPendingCount = computed(() => todoItems.value.filter((t) => t.count > 0).length)

function goTodo(t) {
  router.push(t.to)
}

function goFixImage(it) {
  router.push({ path: '/merchant/products', query: { highlight: it.productId } })
}

function formatMoney(v) {
  if (v == null) return '0.00'
  return Number(v).toFixed(2)
}

/* ---------- 指标展示：分母为 0 / 未加载时显示「—」，与 0 区分 ---------- */
function dashMoney(v) {
  return v == null || v === '' ? '—' : Number(v).toFixed(2)
}
function dashPct(v) {
  return v == null || v === '' ? '—' : `${Number(v).toFixed(2)}%`
}
function dashInt(v) {
  return v == null || v === '' ? '—' : Number(v)
}

async function loadOverview() {
  overviewError.value = ''
  try {
    const res = await merchantOverview()
    Object.assign(overview, res.data || {})
  } catch (e) {
    // 错误态与空态分离：失败时明确提示并可重试，不再静默吞掉
    overviewError.value = (e && e.message) || '网络异常，请稍后重试'
  }
}

async function loadSla() {
  try {
    const res = await merchantFulfillmentSla()
    Object.assign(sla, res.data || {})
  } catch (e) {
    ElMessage.warning('履约时效数据加载失败，请稍后刷新')
  }
}

async function loadSlaPending() {
  try {
    const res = await merchantSlaPendingCount()
    slaPending.value = Number(res.data || 0)
  } catch (e) {
    ElMessage.warning('超时告警数加载失败')
  }
}

async function loadImageAudit() {
  try {
    const res = await merchantImageAudit()
    Object.assign(imageAudit, res.data || {})
    if (!Array.isArray(imageAudit.issues)) imageAudit.issues = []
  } catch (e) {
    ElMessage.warning('商品图巡检加载失败')
  }
}

// ---------- 站外渠道读数 ----------
const trafficDays = ref(30)
const traffic = ref({ rows: [], totalOrders: 0, totalAmount: 0 })

async function loadTraffic() {
  try {
    const res = await merchantTrafficSources(trafficDays.value)
    traffic.value = res.data || { rows: [], totalOrders: 0, totalAmount: 0 }
  } catch (e) {
    traffic.value = { rows: [], totalOrders: 0, totalAmount: 0 }
    ElMessage.warning('站外渠道读数加载失败')
  }
}

function trafficRatio(row) {
  const t = Number(traffic.value.totalAmount || 0)
  if (!t) return '0.0'
  return ((Number(row.payAmount || 0) / t) * 100).toFixed(1)
}

async function loadTrend() {
  const res = await merchantSalesTrend(days.value)
  const data = res.data
  await nextTick()
  if (!chart) chart = initBrandChart(chartRef.value)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['销售额', '订单数'] },
    grid: { left: 50, right: 50, top: 40, bottom: 40 },
    xAxis: { type: 'category', data: data.dates },
    yAxis: [
      { type: 'value', name: '销售额(元)' },
      { type: 'value', name: '订单数' }
    ],
    series: [
      {
        name: '销售额',
        type: 'line',
        smooth: true,
        yAxisIndex: 0,
        data: (data.salesAmounts || []).map((v) => Number(v).toFixed(2)),
        itemStyle: { color: STATUS.success },
        areaStyle: { opacity: 0.12 }
      },
      {
        name: '订单数',
        type: 'bar',
        yAxisIndex: 1,
        data: data.orderCounts || [],
        itemStyle: { color: STATUS.warning }
      }
    ]
  })
}

// 半小时达设置
// 营业时段口径统一为 "HH:mm"：真实后端（LocalTime，Jackson 默认省略 :00 秒）与
// mock 种子/PUT 存储均为该格式；normClock 兼容历史 "HH:mm:ss" 脏数据，
// 避免 el-time-picker(value-format="HH:mm") 解析失败导致输入框显示为空
function normClock(v, fallback) {
  const s = v == null ? '' : String(v).trim()
  return /^\d{1,2}:\d{2}/.test(s) ? s.slice(0, 5) : fallback
}

const halfHourForm = reactive({
  halfHourEnabled: false,
  businessStart: '08:00',
  businessEnd: '22:00',
  deliveryChannel: 'SELF'
})
// 服务端已生效值：判断有没有未保存改动，避免开关拨了没点保存、切走就静默丢失
const halfHourSaved = reactive({
  halfHourEnabled: false,
  businessStart: '08:00',
  businessEnd: '22:00',
  deliveryChannel: 'SELF'
})
const halfHourDirty = computed(
  () =>
    halfHourForm.halfHourEnabled !== halfHourSaved.halfHourEnabled ||
    halfHourForm.businessStart !== halfHourSaved.businessStart ||
    halfHourForm.businessEnd !== halfHourSaved.businessEnd ||
    halfHourForm.deliveryChannel !== halfHourSaved.deliveryChannel
)
const savingHalfHour = ref(false)
// 平台运力可用性（实时）：演示环境平台在线；离线时订单自动降级门店协作运力兜底。
// 服务端未返回该字段时（旧后端）默认视为在线，避免误报离线。
const platformOnline = ref(true)
// 接入的平台供应商（哪家平台 + 接入方式 + 今日发单量）；旧后端未返回时回退通用文案
const platformProvider = ref(null)
const platformProviderName = computed(() => platformProvider.value?.name || '平台运力')
const platformProviderMode = computed(() => platformProvider.value?.mode || '第三方运力')
const platformTodayDispatched = computed(() =>
  platformProvider.value && typeof platformProvider.value.todayDispatched === 'number'
    ? platformProvider.value.todayDispatched
    : null
)

async function loadHalfHour() {
  try {
    const res = await deliverySettings()
    const next = {
      halfHourEnabled: !!res.data.halfHourEnabled,
      businessStart: normClock(res.data.businessStart, '08:00'),
      businessEnd: normClock(res.data.businessEnd, '22:00'),
      deliveryChannel: res.data.deliveryChannel === 'PLATFORM' ? 'PLATFORM' : 'SELF'
    }
    Object.assign(halfHourForm, next)
    Object.assign(halfHourSaved, next)
    platformOnline.value = res.data.platformOnline !== false
    platformProvider.value = res.data.platformProvider || null
  } catch (e) {
    ElMessage.warning('配送设置加载失败')
  }
}

/** 撤销未保存的改动，回到服务端已生效值 */
function resetHalfHour() {
  Object.assign(halfHourForm, halfHourSaved)
  ElMessage.info('已撤销未保存的更改')
}

async function saveHalfHour() {
  if (!halfHourForm.businessStart || !halfHourForm.businessEnd) {
    ElMessage.warning('请设置完整的营业时段')
    return
  }
  if (halfHourForm.businessStart >= halfHourForm.businessEnd) {
    ElMessage.warning('营业时段的开始时间需早于结束时间')
    return
  }
  savingHalfHour.value = true
  try {
    await updateDeliverySettings({
      halfHourEnabled: halfHourForm.halfHourEnabled,
      businessStart: halfHourForm.businessStart,
      businessEnd: halfHourForm.businessEnd,
      deliveryChannel: halfHourForm.deliveryChannel
    })
    // 保存后回读一次，确认落库值（脏标记随之清空）
    await loadHalfHour()
    ElMessage.success(
      `已保存并生效：半小时达${halfHourForm.halfHourEnabled ? '已开启' : '已关闭'}，营业时段 ${halfHourForm.businessStart}–${halfHourForm.businessEnd}，运力渠道${halfHourForm.deliveryChannel === 'PLATFORM' ? '平台运力' : '门店协作运力'}`
    )
  } finally {
    savingHalfHour.value = false
  }
}

const lossBrief = reactive({ summary: '', totals: null, tips: [], actions: [] })

async function loadLossBrief() {
  try {
    const res = await merchantLossBrief()
    const d = res.data || {}
    lossBrief.summary = d.summary || ''
    lossBrief.totals = d.totals || null
    lossBrief.tips = d.tips || []
    lossBrief.actions = d.actions || []
  } catch (e) {
    lossBrief.summary = ''
    ElMessage.warning('损耗简报加载失败')
  }
}

/* ---------- P1 店仓供应 + 批次新鲜度（纯前端聚合：商品可售量 + 已入库批次 + 门店覆盖半径） ---------- */
const shopStock = reactive({
  sellableSku: 0,
  sellableQty: 0,
  sellableValue: 0,
  coverRadius: 0,
  sellableBatches: 0,
  nearExpiryBatches: 0,
  error: ''
})
const freshness = reactive({ total: 0, d3: 0, d7: 0, normal: 0, unknown: 0, remaining: 0, error: '' })

function freshPct(key) {
  if (!freshness.total) return 0
  return Math.round((freshness[key] / freshness.total) * 100)
}

async function loadShopStock() {
  shopStock.error = ''
  freshness.error = ''
  try {
    const [productRes, batchRes, shopRes] = await Promise.all([
      merchantProducts({ page: 1, size: 1000, status: 1 }),
      purchaseBatches({}),
      merchantShopProfile()
    ])

    // 可售供给：在售且有库存的商品
    const records = (productRes.data && productRes.data.records) || []
    const sellable = records.filter((p) => Number(p.stock || 0) > 0)
    shopStock.sellableSku = sellable.length
    shopStock.sellableQty = sellable.reduce((s, p) => s + Number(p.stock || 0), 0)
    shopStock.sellableValue = sellable.reduce(
      (s, p) => s + Number(p.stock || 0) * Number(p.costPrice != null ? p.costPrice : 0),
      0
    )
    shopStock.coverRadius = Number((shopRes.data && shopRes.data.deliveryRadiusKm) || 0)

    // 批次新鲜度：仅统计仍有剩余量的在库批次，按剩余保质期分桶
    const batches = (batchRes.data && Array.isArray(batchRes.data)) ? batchRes.data : []
    const active = batches.filter((b) => Number(b.remaining || 0) > 0)
    let d3 = 0, d7 = 0, normal = 0, unknown = 0
    let remaining = 0
    for (const b of active) {
      remaining += Number(b.remaining || 0)
      const days = b.daysLeft
      if (days == null) unknown++
      else if (days <= 3) d3++
      else if (days <= 7) d7++
      else normal++
    }
    Object.assign(freshness, { total: active.length, d3, d7, normal, unknown, remaining })
    shopStock.sellableBatches = active.length
    shopStock.nearExpiryBatches = d3
  } catch (e) {
    // 店仓与批次两块各自独立报错，便于分别重试
    shopStock.error = (e && e.message) || 'network'
    freshness.error = shopStock.error
  }
}

onMounted(async () => {
  // 六个数据源互不依赖：任一组失败不得中断其余加载（原先顺序 await，概览失败会连带
  // 丢掉 SLA / 图片巡检 / 配送设置 / 运力几组数据）
  await Promise.allSettled([
    loadOverview(),
    loadSla(),
    loadSlaPending(),
    loadImageAudit(),
    loadHalfHour(),
    loadCapacity(),
    loadLossBrief(),
    loadShopStock()
  ])
  // 销售趋势图表懒加载：切到「销售趋势」页签时再初始化
})
onBeforeUnmount(() => {
  if (chart) chart.dispose()
})
</script>

<style scoped>
.sla-item {
  text-align: center;
  padding: 6px 0;
}
.sla-num {
  font-size: var(--fs-2xl);
  font-weight: 700;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
.sla-num.good {
  color: var(--brand-green);
}
.sla-num.warn {
  color: var(--el-color-warning-dark-2);
}
.sla-num.danger {
  color: var(--brand-price);
}
.sla-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 4px;
}
.sla-alert-line {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--brand-price);
}
.sla-alert-line b {
  font-weight: 700;
}

.sla-foot {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

/* 图片质量巡检 */
.ia-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.ia-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
  font-weight: 400;
}
.ia-body {
  display: flex;
  align-items: center;
  gap: 24px;
  flex-wrap: wrap;
}
.ia-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 90px;
}
.ia-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 4px;
}
.ia-issues {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  flex: 1;
}
.ia-more {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.ia-issue-tag {
  cursor: pointer;
}
.ia-issue-tag:hover {
  opacity: 0.85;
}
.ia-hint {
  flex-basis: 100%;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.ia-ok {
  font-size: var(--fs-sm);
  color: var(--brand-green);
}

.dirty-tag {
  margin-left: 10px;
}
.half-hour-tip {
  margin-left: 12px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
/* —— 配送运力实时状态提示（当前生效通道 + 平台可用性） —— */
.delivery-status-hint {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
  width: 100%;
}
.status-note {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
/* —— 骑手运力：头部汇总 + 明细表 + 口径说明 —— */
.capacity-card {
  margin-top: 16px;
}
.cap-head {
  display: flex;
  align-items: center;
  gap: 12px;
}
.cap-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.cap-summary {
  font-size: var(--fs-xs);
  font-weight: 400;
  color: var(--text-4);
}
.cap-summary.is-saturated {
  color: var(--el-color-warning-dark-2);
}
.cap-order {
  color: var(--el-color-primary);
  font-size: var(--fs-sm);
}
.cap-geo {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.cap-none {
  color: var(--text-4);
}
.cap-full {
  color: var(--brand-price);
  font-weight: 600;
}
.cap-degrade {
  margin-bottom: 10px;
}
.cap-note {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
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
.stat-card.warn .stat-value {
  color: var(--brand-accent-text);
}
.trend-toolbar {
  margin-bottom: 12px;
}
.trend-chart {
  width: 100%;
  height: 320px;
}
/* 站外渠道读数卡 */
.traffic-card {
  margin-top: 12px;
}
.traffic-sum {
  font-size: var(--fs-xs);
  color: var(--text-2);
  margin-left: auto;
}
.traffic-code {
  font-family: var(--font-mono, ui-monospace, monospace);
}
.traffic-foot {
  margin-top: 8px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
/* 页签分层：标签与卡片间距收敛，行间距统一 12px */
.dash-tabs :deep(.el-tabs__header) {
  margin-bottom: 10px;
}
.dash-tabs :deep(.el-tabs__content) {
  overflow: visible;
}
.dash-row {
  margin-top: 10px;
  /* 盒马式看板：左右两列等高对齐，卡片不再随内容参差不齐 */
  display: flex;
  flex-wrap: wrap;
}

.dash-row > .el-col {
  display: flex;
}

.dash-row > .el-col > .el-card {
  flex: 1;
  width: 100%;
  display: flex;
  flex-direction: column;
}

.dash-row > .el-col > .el-card :deep(.el-card__body) {
  flex: 1;
}

/* —— 订单状态分布：表格撑满卡片，与右侧待办卡等高 —— */
.status-card :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.status-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.status-total {
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-3);
  background: var(--bg-page, #f1f5f2);
  border-radius: 10px;
  padding: 2px 10px;
}
.status-fill {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.status-table-wrap {
  flex: 1;
  min-height: 0;
}
.status-foot {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 10px;
  margin-top: 8px;
  border-top: 1px dashed var(--border-1);
}
.status-foot-sum {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.status-foot-sum b {
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
/* 状态色点 + 占比迷你条：让分布卡与右侧待办卡一样有视觉层次 */
.status-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-right: 8px;
  vertical-align: middle;
}
.status-bar-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}
.status-bar {
  flex: 1;
  min-width: 40px;
  height: 6px;
  border-radius: 3px;
  background: var(--bg-page, #eef1ee);
  overflow: hidden;
}
.status-bar-fill {
  display: block;
  height: 100%;
  border-radius: 3px;
  transition: width 0.3s ease;
}
.status-ratio {
  flex: none;
  width: 34px;
  text-align: right;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
/* 可跳转的状态行给出「查看」入口 */
.status-go {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: var(--fs-xs);
  color: var(--brand-green);
}
.status-none {
  color: var(--text-4);
}
:deep(.status-row-clickable) {
  cursor: pointer;
}

/* —— 待办提醒：图标 + 说明 + 计数 + 跳转，整行可点 —— */
.todo-card :deep(.el-card__body) {
  padding-top: 12px;
}
.todo-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.todo-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--fs-xs);
  font-weight: 500;
  line-height: 1;
  padding: 4px 10px;
  border-radius: var(--radius-full);
}
.todo-badge.is-pending {
  color: var(--brand-accent-text);
  background: var(--amber-tint);
}
.todo-badge.is-clear {
  color: var(--brand-green);
  background: var(--brand-green-tint);
}
.todo-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.todo-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  border: 1px solid var(--border-2);
  border-radius: var(--radius-md);
  background: var(--bg-card);
  cursor: pointer;
  transition:
    border-color 0.18s ease,
    background 0.18s ease;
}
.todo-item:hover,
.todo-item:focus-visible {
  border-color: var(--mint-border);
  background: var(--bg-hover);
  outline: none;
}
.todo-ico {
  width: 30px;
  height: 30px;
  flex: none;
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
}
.tone-green .todo-ico {
  background: var(--brand-green-tint);
  color: var(--brand-green);
}
.tone-amber .todo-ico {
  background: var(--amber-tint-deep);
  color: var(--brand-accent-text);
}
.tone-danger .todo-ico {
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger-dark-2);
}
.tone-neutral .todo-ico {
  background: var(--el-color-info-light-9);
  color: var(--el-color-info-dark-2);
}
.todo-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.todo-label {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-1);
}
.todo-desc {
  font-size: var(--fs-xs);
  color: var(--text-4);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-count {
  font-size: var(--fs-md);
  font-weight: 700;
  color: var(--text-4);
  font-variant-numeric: tabular-nums;
  min-width: 24px;
  text-align: right;
}
.tone-green .todo-count {
  color: var(--brand-green);
}
.tone-amber .todo-count {
  color: var(--brand-accent-text);
}
.tone-danger .todo-count {
  color: var(--el-color-danger-dark-2);
}
.todo-go {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  flex: none;
  font-size: var(--fs-xs);
  color: var(--brand-green);
}
.todo-item.is-empty .todo-main,
.todo-item.is-empty .todo-ico,
.todo-item.is-empty .todo-go {
  opacity: 0.55;
}
.todo-item.is-empty .todo-go {
  color: var(--text-4);
}

/* 损耗顾问简报 */
.loss-summary {
  font-size: 13px;
  line-height: 1.7;
  margin-bottom: 10px;
}
.loss-totals {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  font-size: 13px;
  color: var(--text-2);
  margin-bottom: 8px;
}
.loss-totals b {
  color: var(--text-1);
  font-size: 15px;
}
.loss-totals b.good {
  color: var(--brand-accent);
}
.loss-totals b.warn {
  color: var(--brand-price);
}
.loss-tips {
  font-size: 12px;
  color: var(--text-2);
  line-height: 1.8;
  margin-bottom: 8px;
}
.loss-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 6px;
}

/* ---------- 五项经营指标 / 今日速览 / 店仓与批次 ---------- */
.dash-error {
  margin-bottom: 12px;
}
.metric-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}
.metric-card :deep(.el-card__body) {
  padding: 14px 16px;
}
.metric-card.clickable {
  cursor: pointer;
}
.metric-label {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.q-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 1px solid var(--text-4);
  font-size: 10px;
  color: var(--text-4);
  cursor: help;
}
.metric-value {
  margin-top: 6px;
  font-size: var(--fs-2xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.2;
}
.metric-value.money {
  color: var(--brand-price);
}
.metric-unit {
  margin-left: 3px;
  font-size: var(--fs-xs);
  font-weight: 400;
  color: var(--text-4);
}
.metric-sub {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.today-card {
  margin-bottom: 16px;
}
.today-card :deep(.el-card__body) {
  padding: 12px 16px;
}
.today-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}
.today-title {
  font-weight: 600;
  color: var(--text-1);
}
.today-note {
  flex: 1;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.today-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}
.today-item {
  text-align: center;
  padding: 4px 0;
}
.today-num {
  font-size: 20px;
  font-weight: 700;
  color: var(--text-1);
}
.today-num.money {
  color: var(--brand-price);
}
.today-label {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.sh-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  text-align: center;
}
.sh-num {
  font-size: 18px;
  font-weight: 700;
  color: var(--text-1);
}
.sh-num.money {
  color: var(--brand-price);
}
.sh-label {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.sh-foot {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.sh-foot .warn {
  color: var(--brand-price);
}
.sh-error {
  font-size: var(--fs-xs);
  color: var(--brand-price);
}
.fresh-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.fresh-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.fresh-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.fresh-dot.danger,
.fresh-seg.danger {
  background: var(--brand-price);
}
.fresh-dot.warn,
.fresh-seg.warn {
  background: var(--el-color-warning);
}
.fresh-dot.good,
.fresh-seg.good {
  background: var(--brand-green);
}
.fresh-dot.info,
.fresh-seg.info {
  background: var(--text-4);
}
.fresh-bar {
  display: flex;
  height: 10px;
  border-radius: 5px;
  overflow: hidden;
  margin-top: 12px;
  background: var(--bg-2);
}
.fresh-seg {
  height: 100%;
}
.fresh-empty {
  margin-top: 12px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.sla-half {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.sla-half b.good {
  color: var(--brand-green);
}
.sla-half b.warn {
  color: var(--brand-price);
}
.sla-empty {
  margin-top: 8px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

/* ---------- 窄屏断点：五指标 5 → 2 → 1 列，速览与店仓同步折叠 ---------- */
@media (max-width: 1100px) {
  .metric-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .today-grid,
  .sh-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 640px) {
  .metric-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .today-grid,
  .sh-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>