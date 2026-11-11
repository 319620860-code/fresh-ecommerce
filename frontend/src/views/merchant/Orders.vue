<template>
  <div class="merchant-orders">
    <!-- 满载预警联动：门店协作运力枯竭时提前告知——此时新订单/重派都会挂不上骑手（平台运力单不受影响） -->
    <el-alert
      v-if="capacitySaturated && deliveryChannel !== 'PLATFORM'"
      type="warning"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    >
      <template #title>
        门店协作运力已满载：空闲骑手 0 / {{ capacity.total }} 人，新订单将不挂骑手（平台运力单不受影响）。
        <el-button link type="primary" size="small" @click="$router.push('/merchant/dashboard')">查看运力明细</el-button>
      </template>
    </el-alert>
    <!-- 结构性不可派告警：可关闭且本会话只提示一次，并直达待发货异常单 -->
    <el-alert
      v-if="structuralBlocked && !alertDismissed"
      type="error"
      show-icon
      :closable="true"
      style="margin-bottom: 12px"
      @close="dismissDispatchAlert"
    >
      <template #title>
        存在结构性不可派订单：{{ capacity.degradeReason || '待发货单未挂骑手且无法自动派单' }}。门店协作运力渠道单将自动转平台运力；平台渠道单将在 15 分钟后超时自动关单并全额退款。
        <el-button link type="primary" size="small" @click="showAbnormalOrders"
          >查看待发货异常单</el-button
        >
      </template>
    </el-alert>
    <el-card shadow="never">
      <div style="display: flex; align-items: center; justify-content: space-between">
        <el-tabs v-model="statusFilter" @tab-change="onTabChange">
          <el-tab-pane label="全部" name="" />
          <el-tab-pane label="待支付" name="CREATED" />
          <el-tab-pane label="待发货" name="PAID" />
          <el-tab-pane label="已发货" name="SHIPPED" />
          <el-tab-pane label="已收货" name="DELIVERED" />
          <el-tab-pane label="已完成" name="COMPLETED" />
          <el-tab-pane label="已取消" name="CANCELLED" />
        </el-tabs>
        <div style="display: flex; align-items: center; gap: 8px">
          <span style="color: var(--text-3); font-size: var(--fs-sm)">每页</span>
          <el-input-number
            v-model="size"
            :min="1"
            :max="500"
            :step="5"
            controls-position="right"
            size="small"
            style="width: 110px"
            @change="onSizeChange"
          />
          <span style="color: var(--text-3); font-size: var(--fs-sm)">条</span>
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
        </div>
      </div>

      <!-- 通知定位提示条：从通知点进来时展示，可一键清除 -->
      <el-alert
        v-if="locateNo"
        type="success"
        show-icon
        :closable="true"
        style="margin-bottom: 12px"
        @close="clearLocate"
      >
        <template #title>
          已定位订单 {{ locateNo }}（高亮行）
          <el-button link type="primary" size="small" @click="scrollToLocate(true)">跳转到该行</el-button>
        </template>
      </el-alert>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <el-table
        ref="tableRef"
        :data="rows"
        v-loading="loading"
        border
        stripe
        :row-class-name="rowClassName"
        :empty-text="statusFilter ? '当前状态下暂无订单' : '暂无订单数据'"
      >
        <el-table-column prop="orderNo" label="订单号" width="215" />
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ row.statusText }}</el-tag>
            <el-tag
              v-if="row.coldBlocked && row.status === 'PAID'"
              type="warning"
              size="small"
              effect="plain"
              round
              style="margin-left: 4px"
              >温控暂缓</el-tag
            >
          </template>
        </el-table-column>
        <el-table-column label="类型" width="80">
          <template #default="{ row }">{{ row.orderTypeText }}</template>
        </el-table-column>
        <el-table-column label="实付" width="90">
          <template #default="{ row }">¥{{ row.payAmount }}</template>
        </el-table-column>
        <el-table-column label="收货人" width="145">
          <template #default="{ row }">
            <div class="receiver-cell">
              <span>{{ row.receiverName }}</span>
              <span class="receiver-phone">{{ row.receiverPhone }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="退款" width="85">
          <template #default="{ row }">
            <el-tag v-if="row.refundStatus && row.refundStatus !== 'NONE'" :type="refundTagType(row.refundStatus)" size="small" round>{{
              row.refundStatusText
            }}</el-tag>
            <span v-else class="refund-none">—</span>
          </template>
        </el-table-column>
        <el-table-column label="配送" width="190">
          <template #default="{ row }">
            <!-- 渠道快照：每单常驻一个运力渠道标签，明确是平台运力还是门店协作运力（双通道一目了然） -->
            <el-tag
              :type="row.deliveryChannel === 'PLATFORM' ? 'primary' : 'success'"
              size="small"
              effect="plain"
              round
              >{{ row.deliveryChannel === 'PLATFORM' ? platformProviderName : '门店协作运力' }}</el-tag
            >
            <div class="receiver-cell" style="margin-top: 4px">
              <template v-if="row.deliveryChannel === 'PLATFORM'">
                <!-- 平台发单流水：运单号 + 骑手 + 发单状态（已发单/取货/送达），接的哪家平台、派没派单全程可见 -->
                <span v-if="row.platformShipNo" class="platform-ship-no">{{ row.platformShipNo }}</span>
                <span>{{ row.platformRider || '待平台接单' }}</span>
                <span class="platform-status-text">{{ platformStatusText(row) }}</span>
              </template>
              <template v-else>
                <span v-if="row.riderName">{{ row.riderName }}</span>
                <!-- 自有单未挂骑手：可恢复原因由每分钟补派自动重试；结构性原因提供一键降级与退款终态 -->
                <template v-else-if="canRedispatch(row)">
                  <el-tooltip
                    placement="top"
                    :content="'未挂骑手：' + (capacity.degradeReason || '运力未匹配') + '。运力恢复后每分钟自动补派；若属超服务半径等结构性原因，重试无效，请转平台运力或取消订单全额退款'"
                  >
                    <el-tag type="warning" size="small" effect="plain" round>未挂骑手</el-tag>
                  </el-tooltip>
                  <el-button
                    link
                    type="primary"
                    size="small"
                    :loading="redispatchingNo === row.orderNo"
                    style="margin-left: 4px"
                    @click="onRedispatch(row)"
                    >重新派单</el-button
                  >
                  <el-button
                    v-if="canFallback(row)"
                    link
                    type="success"
                    size="small"
                    :loading="fallbackingNo === row.orderNo"
                    style="margin-left: 4px"
                    @click="onFallback(row)"
                    >转平台运力</el-button
                  >
                </template>
                <span v-else class="refund-none">—</span>
              </template>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="下单时间" width="135">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="255" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.refundStatus === 'APPLIED'"
              link
              type="danger"
              @click="openRefundAudit(row)"
              >退款审核</el-button
            >
            <template v-if="row.status === 'PAID' && !row.aftersalePending && !refundPending(row)">
              <!-- 温控异常：冻结发货，给商家两条可执行出口 -->
              <template v-if="row.coldBlocked">
                <el-tooltip :content="coldHoldText(row)" placement="top">
                  <span class="ship-blocked"><el-button link type="success" disabled>发货</el-button></span>
                </el-tooltip>
                <el-button link type="warning" @click="openColdHold(row)">联系用户改约</el-button>
                <el-button
                  link
                  type="danger"
                  :loading="cancelingNo === row.orderNo"
                  @click="onColdHoldRefund(row)"
                  >发起退款</el-button
                >
              </template>
              <!-- 履约按阶段只显示「下一步」：未拣货 → 拣货完成 → 发货，避免三个按钮并排误点；
                   平台运力单由平台骑手取货自动发货，商家无需手动点发货 -->
              <template v-else-if="row.deliveryChannel === 'PLATFORM'">
                <el-tag type="primary" size="small" effect="plain" round>平台骑手将取货发货</el-tag>
              </template>
              <template v-else>
                <el-button
                  v-if="!row.pickingStarted"
                  link
                  type="primary"
                  :loading="pickingNo === row.orderNo"
                  @click="onStartPicking(row)"
                  >开始拣货</el-button
                >
                <el-button
                  v-else-if="!row.packed"
                  link
                  type="warning"
                  :loading="packingNo === row.orderNo"
                  @click="onPickingDone(row)"
                  >拣货完成</el-button
                >
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="shippingNo === row.orderNo"
                  @click="onShip(row)"
                  >发货</el-button
                >
              </template>
            </template>
            <!-- 存在待处理的售后工单：履约动作冻结，避免边售后边发货 -->
            <el-tag
              v-else-if="row.status === 'PAID' && row.aftersalePending"
              type="warning"
              size="small"
              effect="plain"
              round
              >售后处理中</el-tag
            >
            <!-- 平台运力单：配送由平台推进（模拟任务自动取货/送达），无需商家代推或转发上报链接 -->
            <el-button
              v-if="row.status === 'SHIPPED' && row.deliveryChannel !== 'PLATFORM'"
              link
              type="warning"
              :loading="simulatingNo === row.orderNo"
              @click="onSimulate(row)"
              >推进配送（演示）</el-button
            >
            <el-button
              v-if="row.status === 'SHIPPED' && row.deliveryChannel !== 'PLATFORM'"
              link
              type="primary"
              :loading="linkingNo === row.orderNo"
              @click="onReportLink(row)"
              >骑手上报链接</el-button
            >
            <el-button
              v-if="(row.status === 'PAID' && !row.aftersalePending && !row.coldBlocked && !row.pickingStarted) || row.status === 'CREATED'"
              link
              type="danger"
              :loading="cancelingNo === row.orderNo"
              @click="onCancel(row)"
              >取消订单</el-button
            >
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <!-- 分页是服务端分页（每页 size 条）：限高由控制台全局表格增强器统一处理；
           每页条数用上方数字输入框自定（1–500），不再受固定档位限制 -->
      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next, jumper"
        background
        style="margin-top: 12px; justify-content: flex-end"
        @current-change="load"
      />
    </el-card>

    <el-drawer v-model="drawer" title="订单详情" size="460px">
      <template v-if="detail">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ detail.statusText }}</el-descriptions-item>
          <el-descriptions-item label="类型">{{ detail.orderTypeText }}</el-descriptions-item>
          <el-descriptions-item label="配送方式">{{ detail.deliveryTypeText }}</el-descriptions-item>
          <el-descriptions-item label="配送模式">
            <el-tag
              size="small"
              :type="detail.deliveryMode === 'HALF_HOUR' ? 'danger' : 'info'"
              effect="light"
            >
              {{ DELIVERY_MODE[detail.deliveryMode] || '标准配送' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="实付金额">¥{{ detail.payAmount }}</el-descriptions-item>
          <el-descriptions-item label="收货人"
            >{{ detail.receiverName }} {{ detail.receiverPhone }}</el-descriptions-item
          >
          <el-descriptions-item label="收货地址">{{ detail.receiverAddress }}</el-descriptions-item>
          <el-descriptions-item label="备注">{{ detail.remark || '无' }}</el-descriptions-item>
          <template v-if="detail.refundStatus && detail.refundStatus !== 'NONE'">
            <el-descriptions-item label="退款状态">{{ detail.refundStatusText }}</el-descriptions-item>
            <el-descriptions-item label="退款原因">{{ detail.refundReason || '无' }}</el-descriptions-item>
            <el-descriptions-item label="审核备注">{{ detail.refundAuditRemark || '无' }}</el-descriptions-item>
            <el-descriptions-item label="退款金额">¥{{ detail.refundAmount }}</el-descriptions-item>
          </template>
        </el-descriptions>
        <!-- 售后工单（最新在前）：与上方「整单退款」字段分开呈现，展示用户最新售后原因与处理进度 -->
        <template v-if="detail.aftersaleTickets && detail.aftersaleTickets.length">
          <el-divider>售后工单（{{ detail.aftersaleTickets.length }}）</el-divider>
          <div v-for="t in detail.aftersaleTickets" :key="t.id" class="as-row">
            <div class="as-row-head">
              <el-tag
                size="small"
                round
                :type="t.status === 'REFUNDED' ? 'success' : t.status === 'PENDING' ? 'warning' : 'info'"
                >{{ t.statusText }}</el-tag
              >
              <span class="as-row-type">{{ t.typeText }}</span>
              <span class="as-row-no">{{ t.ticketNo }}</span>
              <span style="flex: 1"></span>
              <!-- 待处理工单：商家可同意退款或拒绝（48h 未处理将自动同意） -->
              <template v-if="t.status === 'PENDING'">
                <el-button size="small" type="success" :loading="handlingNo === t.ticketNo" @click="onTicketHandle(t, true)"
                  >同意退款</el-button
                >
                <el-button size="small" type="danger" plain :loading="handlingNo === t.ticketNo" @click="onTicketHandle(t, false)"
                  >拒绝</el-button
                >
              </template>
            </div>
            <div class="as-row-reason">{{ t.reason }}</div>
            <div class="as-row-meta">
              {{ t.productName }} ×{{ t.quantity }} · 预估 ¥{{ t.applyAmount }}
              <template v-if="t.type === 'WEIGHT' && t.specWeight">
                · 标重 {{ t.specWeight * t.quantity }}g · 实重 {{ t.actualWeight ?? '--' }}g</template
              >
              <template v-if="t.refundDiff != null && t.refundDiff > 0"> · 已退补差 ¥{{ t.refundDiff }}</template>
              · {{ formatTime(t.createdAt) }}
            </div>
            <div v-if="t.handleRemark" class="as-row-meta">处理备注：{{ t.handleRemark }}</div>
          </div>
        </template>
        <el-divider>商品明细</el-divider>
        <div v-for="it in detail.items" :key="it.id" class="order-item">
          <img v-if="isImageRef(it.productImage)" :src="withImageVersion(it.productImage)" class="oi-img" alt="" />
          <span v-else class="oi-emoji"><el-icon><Box /></el-icon></span>
          <div class="oi-info">
            <div>{{ it.productName }}</div>
            <div class="oi-meta">
              ¥{{ it.price }} × {{ it.quantity }}
              <!-- D2 规格透明：拣货称重实重公示 -->
              <el-tag v-if="it.actualWeight" size="small" type="success" effect="plain" style="margin-left: 6px"
                >实重 {{ it.actualWeight }}g</el-tag
              >
            </div>
          </div>
          <div class="oi-sub">
            ¥{{ it.subtotal }}
            <!-- 拣货/打包环节可录入称重实重（已发货后不再可改） -->
            <el-button
              v-if="['PAID', 'PICKING'].includes(detail.status)"
              link
              type="primary"
              size="small"
              style="display: block; margin-left: auto"
              @click="openWeight(it)"
              >{{ it.actualWeight ? '改称重' : '称重' }}</el-button
            >
          </div>
        </div>
      </template>
    </el-drawer>

    <!-- D2 拣货称重弹窗：录入秤读数（克），作为缺重公示与售后自动补差的比对基线 -->
    <el-dialog v-model="weightDialog" title="拣货称重" width="380px">
      <template v-if="weightItem">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="商品">{{ weightItem.productName }}</el-descriptions-item>
          <el-descriptions-item label="数量">× {{ weightItem.quantity }}</el-descriptions-item>
        </el-descriptions>
        <div style="margin-top: 14px">
          <div class="refund-remark-label">实重（克）</div>
          <el-input-number
            v-model="weightValue"
            :min="1"
            :max="100000"
            :precision="0"
            style="width: 100%"
            placeholder="按秤读数录入，如 540"
          />
        </div>
      </template>
      <template #footer>
        <el-button @click="weightDialog = false">取消</el-button>
        <el-button type="primary" :loading="weightSaving" @click="submitWeight">保存</el-button>
      </template>
    </el-dialog>

    <!-- 温控异常暂缓发货：发货按钮已冻结，这里给商家联系改约 / 退款两条出口 -->
    <el-dialog v-model="coldDialog" title="温控异常 · 暂缓发货" width="480px">
      <template v-if="coldRow">
        <el-alert type="warning" :closable="false" show-icon :title="coldHoldText(coldRow)" />
        <el-descriptions :column="1" border size="small" style="margin-top: 14px">
          <el-descriptions-item label="订单号">{{ coldRow.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="收货人">{{ coldRow.receiverName }}</el-descriptions-item>
          <el-descriptions-item label="联系电话">{{ coldRow.receiverPhone }}</el-descriptions-item>
        </el-descriptions>
        <div class="cold-contact-tip">
          建议先致电用户说明温控复检情况，协商改约配送时间；用户也可无责取消并全额退款。
        </div>
      </template>
      <template #footer>
        <el-button @click="coldDialog = false">关闭</el-button>
        <el-button @click="copyReceiverPhone">复制电话</el-button>
        <el-button
          type="danger"
          plain
          :loading="cancelingNo === coldRow?.orderNo"
          @click="onColdHoldRefund(coldRow)"
          >发起退款</el-button
        >
      </template>
    </el-dialog>

    <!-- 退款审核弹窗：同意则原子退款（支付单原路退回 + 订单取消 + 库存/优惠券/积分回退） -->
    <el-dialog v-model="refundDialog" title="退款审核" width="440px">
      <template v-if="refundRow">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="订单号">{{ refundRow.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="退款金额">¥{{ refundRow.refundAmount }}</el-descriptions-item>
          <el-descriptions-item label="退款原因">{{ refundRow.refundReason }}</el-descriptions-item>
        </el-descriptions>
        <div class="refund-remark">
          <div class="refund-remark-label">审核备注（将展示给用户）</div>
          <el-input v-model="refundRemark" type="textarea" :rows="2" maxlength="100" placeholder="如：同意退款，货款将原路退回" />
        </div>
      </template>
      <template #footer>
        <el-button @click="refundDialog = false">取消</el-button>
        <el-button type="danger" :loading="refundSubmitting" @click="submitRefundAudit(false)">驳回申请</el-button>
        <el-button type="primary" :loading="refundSubmitting" @click="submitRefundAudit(true)">同意退款</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  merchantOrders,
  merchantOrdersExport,
  merchantOrderDetail,
  merchantShip,
  merchantSimulate,
  merchantStartPicking,
  merchantPickingDone,
  merchantRefundAudit,
  merchantCancelOrder,
  merchantRecordWeight,
  merchantHandleAftersale,
  merchantRedispatch,
  merchantFallbackToPlatform,
  riderCapacity,
  deliverySettings
} from '@/api/merchant'
import { merchantOrderReportLink } from '@/api/delivery'
import { formatTime } from '@/utils/formatTime'
import { DELIVERY_MODE } from '@/utils/labels'
import { isImageRef, withImageVersion } from '@/utils/productImage'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'

const rows = ref([])
const loading = ref(false)
const errorText = ref('')
const tableRef = ref(null)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('')

// ---------- 每页条数切换 ----------
function onSizeChange() {
  page.value = 1
  load(true)
}

const drawer = ref(false)
const detail = ref(null)
const shippingNo = ref(null)
const simulatingNo = ref(null)
const linkingNo = ref(null)
const pickingNo = ref(null)
const redispatchingNo = ref(null)
const fallbackingNo = ref(null)

// ---------- 自有运力快照：满载横幅 + 未挂骑手原因（与工作台运力卡同一接口） ----------
const capacity = reactive({ total: 0, idle: 0, freeCapacity: 0, degradeReason: '' })
const deliveryChannel = ref('SELF')
const capacitySaturated = computed(() => capacity.total > 0 && capacity.idle === 0)
/** 结构性不可派：与「运力暂时满载」区分开，重试无意义，需降级或退款终态 */
/** 服务重启会清空运力模块内存里的 lastDegrade，所以同时按列表里的未挂骑手 PAID 单兜底 */
const structuralBlocked = computed(() =>
  /超出全部骑手服务半径|本店暂无骑手/.test(capacity.degradeReason || '') ||
  rows.value.some(canFallback)
)
const alertDismissed = ref(sessionStorage.getItem('fresh_dispatch_alert_dismissed') === '1')
function dismissDispatchAlert() {
  alertDismissed.value = true
  sessionStorage.setItem('fresh_dispatch_alert_dismissed', '1')
}

// ---------- 平台运力接入信息：接的哪家平台（设置接口 platformProvider，缺省回退通用文案） ----------
const platformProvider = ref(null)
const platformProviderName = computed(() => platformProvider.value?.name || '平台运力')

/** 平台单发单状态文案：优先取 platformStatus（发单流水），无则按订单状态推导（兼容旧数据/未返回字段的后端） */
function platformStatusText(row) {
  const s = row.platformStatus
  if (s === 'DISPATCHED') return '已发单·等待骑手接单'
  if (s === 'PICKED_UP') return '骑手已取货·配送中'
  if (s === 'DELIVERED') return '骑手已送达'
  if (s === 'FAILED') return '发单失败·已转门店协作运力'
  if (row.status === 'PAID') return '已发单·等待骑手接单'
  if (row.status === 'SHIPPED') return '骑手已取货·配送中'
  if (row.status === 'DELIVERED' || row.status === 'COMPLETED') return '骑手已送达'
  return ''
}

async function loadCapacity() {
  try {
    const [cap, settings] = await Promise.all([riderCapacity(), deliverySettings()])
    Object.assign(capacity, {
      total: cap.data?.total || 0,
      idle: cap.data?.idle || 0,
      freeCapacity: cap.data?.freeCapacity || 0,
      degradeReason: cap.data?.degradeReason || ''
    })
    deliveryChannel.value = settings.data?.deliveryChannel || 'SELF'
    platformProvider.value = settings.data?.platformProvider || null
  } catch (e) {
    // 运力快照失败不阻塞订单列表（横幅/按钮按无数据降级隐藏）
  }
}
const packingNo = ref(null)
const cancelingNo = ref(null)

// 温控异常暂缓发货
const coldDialog = ref(false)
const coldRow = ref(null)

function coldHoldText(row) {
  const h = row?.coldHold
  if (!h) return '该订单冷链温控异常，门店复检中，暂不可发货'
  return `温控异常：「${h.productName}」最近采样 ${h.temp}℃（合规 ${h.zoneMin}~${h.zoneMax}℃），复检通过前暂不可发货`
}

function openColdHold(row) {
  coldRow.value = row
  coldDialog.value = true
}

async function copyReceiverPhone() {
  const phone = coldRow.value?.receiverPhone
  if (!phone) return
  try {
    await navigator.clipboard.writeText(phone)
    ElMessage.success('电话已复制')
  } catch (e) {
    ElMessage.warning('复制失败，请手动选择电话')
  }
}

function onColdHoldRefund(row) {
  if (!row) return
  coldDialog.value = false
  onCancel(row, '冷链温控异常，无法按时履约，全额退款')
}

// D2 拣货称重
const weightDialog = ref(false)
const weightItem = ref(null)
const weightValue = ref(null)
const weightSaving = ref(false)

function openWeight(it) {
  weightItem.value = it
  weightValue.value = it.actualWeight || null
  weightDialog.value = true
}

async function submitWeight() {
  if (!weightValue.value || weightValue.value <= 0) {
    ElMessage.warning('请录入秤读数（克）')
    return
  }
  weightSaving.value = true
  try {
    await merchantRecordWeight(weightItem.value.id, weightValue.value)
    ElMessage.success('实重已录入')
    weightDialog.value = false
    if (detail.value) await openDetail({ orderNo: detail.value.orderNo })
  } finally {
    weightSaving.value = false
  }
}

/**
 * 商家主动取消（缺货关单）：待支付直接取消，已支付未发货取消即原路退款。
 * 后端对已发货订单会拒绝，这里在弹窗文案上先做提示，避免误操作。
 */
async function onCancel(row, defaultReason = '缺货，无法履约') {
  const paid = row.status !== 'CREATED'
  let reason = ''
  try {
    const res = await ElMessageBox.prompt(
      `订单 ${row.orderNo} 将${paid ? '取消并全额原路退款' : '直接取消并释放占用库存'}，确定继续？`,
      '商家取消订单',
      {
        confirmButtonText: '确认取消',
        cancelButtonText: '返回',
        inputPlaceholder: '取消原因（如：缺货、商品报废）',
        inputValue: defaultReason,
        type: 'warning'
      }
    )
    reason = res.value || ''
  } catch (e) {
    return
  }
  cancelingNo.value = row.orderNo
  try {
    await merchantCancelOrder(row.orderNo, reason)
    ElMessage.success(paid ? '订单已取消，货款原路退回' : '订单已取消，库存已释放')
    await load()
  } finally {
    cancelingNo.value = null
  }
}

// ---------- 退款审核 ----------
const refundDialog = ref(false)
const refundRow = ref(null)
const refundRemark = ref('')
const refundSubmitting = ref(false)

/** 退款在审（已申请/已通过待打款）：此时不得再拣货/发货 */
function refundPending(row) {
  return ['APPLIED', 'APPROVED'].includes(row.refundStatus)
}

function refundTagType(rs) {
  return { APPLIED: 'warning', APPROVED: 'primary', REJECTED: 'info', REFUNDED: 'success' }[rs] || 'info'
}

function openRefundAudit(row) {
  refundRow.value = row
  refundRemark.value = ''
  refundDialog.value = true
}

async function submitRefundAudit(approve) {
  refundSubmitting.value = true
  try {
    await merchantRefundAudit(refundRow.value.orderNo, approve, refundRemark.value)
    ElMessage.success(approve ? '已同意退款，货款将原路退回' : '已驳回退款申请')
    refundDialog.value = false
    await load()
  } finally {
    refundSubmitting.value = false
  }
}

const statusTypeMap = {
  CREATED: 'info',
  PAID: 'warning',
  SHIPPED: 'primary',
  DELIVERED: 'success',
  COMPLETED: 'success',
  CANCELLED: 'danger'
}
function statusType(s) {
  return statusTypeMap[s] || 'info'
}

async function load(shouldScroll = false) {
  loading.value = true
  errorText.value = ''
  try {
    const res = await merchantOrders({ status: statusFilter.value, page: page.value, size: size.value })
    const list = res.data?.records || []
    // 定位期间把目标行置顶：表格深处的行会被告警条/横幅挤出视口，单靠滚动不可靠。
    // 只调整当前页顺序，分页与总数不变，关闭定位提示即恢复原顺序。
    if (locateNo.value) {
      const idx = list.findIndex((r) => r.orderNo === locateNo.value)
      if (idx > 0) list.unshift(list.splice(idx, 1)[0])
    }
    rows.value = list
    total.value = res.data?.total || 0
  } catch (e) {
    errorText.value = humanError(e, '订单列表加载失败，请稍后重试')
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
  // 仅用户主动切换页签/条数时滚动到订单表；定位流程内部调用不滚动
  if (shouldScroll) await scrollToResult(tableRef)
}

// ---------- 通知定位：/merchant/orders?orderNo=X → 自动翻到所在页并高亮 ----------
const route = useRoute()
const router = useRouter()
const locateNo = ref('')

/** 通知跳转进入时：先按订单号确认存在，再在「全部」视图分页扫描到所在页 */
async function locateFromQuery() {
  const target = String(route.query.orderNo || '')
  if (!target) return
  locateNo.value = '' // 先清掉，确保同页重复点击（_locate 变化）时高亮脉冲重新播放
  await nextTick()
  try {
    const hit = await merchantOrders({ orderNo: target, page: 1, size: 1 })
    if (!hit.data?.records?.length) {
      ElMessage.warning(`未找到订单 ${target}，可能已被删除`)
      return
    }
    statusFilter.value = ''
    page.value = 1
    await load()
    const maxPage = Math.min(Math.ceil(total.value / size.value) || 1, 50)
    let found = rows.value.some((r) => r.orderNo === target)
    for (let p = 2; !found && p <= maxPage; p++) {
      page.value = p
      await load()
      found = rows.value.some((r) => r.orderNo === target)
    }
    if (!found) {
      ElMessage.warning(`未找到订单 ${target}`)
      return
    }
    locateNo.value = target
    await load() // 目标行置顶后再滚动，保证一定落在表格首行
    await scrollToLocate()
  } catch (e) {
    // 接口错误已有统一提示
  }
}

/** 表格行渲染是异步的：轮询等待高亮行出现后把它滚进视口，并持续校正 2s */
async function scrollToLocate(force = false) {
  const apply = (must) => {
    const el = document.querySelector('.el-table .el-table__body tr.order-locate')
    if (!el) return false
    const r = el.getBoundingClientRect()
    // el-table 内部还有一层 .el-scrollbar__wrap 可滚动，只滚外层 .console-main 到不了底；
    // 交给浏览器一次性滚动所有可滚动祖先。必须瞬时（不用 smooth），否则动画会被
    // 后续的告警条插入 / 表格重渲染打断，停在半路 —— 表现就是「提示说已定位，却看不到高亮行」。
    if (must || r.top < 0 || r.bottom > window.innerHeight) {
      el.scrollIntoView({ block: 'center', behavior: 'auto' })
    }
    return true
  }
  for (let i = 0; i < 8; i++) {
    await nextTick()
    if (apply(force)) break
    await new Promise((r) => setTimeout(r, 150))
  }
  // 横幅/告警条插入、表格重渲染、分页数据落地都可能把行顶出视口，2s 内逐帧校正
  const deadline = Date.now() + 2000
  const guard = () => {
    if (Date.now() > deadline) return
    apply(false)
    requestAnimationFrame(guard)
  }
  requestAnimationFrame(guard)
}

function rowClassName({ row }) {
  return row.orderNo === locateNo.value ? 'order-locate' : ''
}

function clearLocate() {
  const had = !!locateNo.value
  locateNo.value = ''
  if (route.query.orderNo) router.replace({ query: {} })
  if (had) load() // 恢复定位前的列表顺序
}

/**
 * 结构性不可派告警的「查看待发货异常单」：不只是切页签，而是定位到那张
 * 未挂骑手、自有渠道的 PAID 单并高亮滚动。
 * 旧实现只改 statusFilter，把通知定位（目标常是已发货单）留在提示条里，
 * 于是出现「提示说已定位（高亮行），当前待发货列表却没有高亮行」的脱节。
 */
async function showAbnormalOrders() {
  clearLocate()
  statusFilter.value = 'PAID'
  page.value = 1
  await load()
  const maxPage = Math.min(Math.ceil(total.value / size.value) || 1, 50)
  let target = rows.value.find(canFallback)
  for (let p = 2; !target && p <= maxPage; p++) {
    page.value = p
    await load()
    target = rows.value.find(canFallback)
  }
  if (!target) {
    ElMessage.info('当前没有待发货异常单')
    return
  }
  locateNo.value = target.orderNo
  await load() // 目标行置顶
  await scrollToLocate()
}

/** 切状态页签视为放弃定位（该状态下可能看不到目标订单） */
function onTabChange() {
  if (locateNo.value) clearLocate()
  if (route.query.status) router.replace({ query: {} })
  load(true)
}

/**
 * 看板待办跳转：/merchant/orders?status=PAID 直接落在对应状态页签。
 * 只接受页签已有的状态，脏参数回落「全部」并提示，避免列表空得莫名其妙。
 */
const STATUS_TABS = ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED', 'CANCELLED']
function applyStatusQuery() {
  const s = String(route.query.status || '')
  if (!s) return false
  if (!STATUS_TABS.includes(s)) {
    ElMessage.warning(`未知的订单状态筛选「${s}」，已按全部展示`)
    return false
  }
  statusFilter.value = s
  page.value = 1
  return true
}

onMounted(async () => {
  applyStatusQuery()
  // 等运力快照回来再定位：告警条插入会改变页面高度，否则刚滚好的位置会被顶掉
  await loadCapacity()
  await load()
  await locateFromQuery()
})

/** 已停留在本页时再点通知：同订单会追加一次性参数，需要按完整地址重新定位 */
watch(
  () => route.fullPath,
  () => {
    if (route.query.orderNo) {
      locateFromQuery()
      return
    }
    if (applyStatusQuery()) load()
  }
)

async function openDetail(row) {
  const res = await merchantOrderDetail(row.orderNo)
  detail.value = res.data
  drawer.value = true
}

const handlingNo = ref('')

/** 商家处理售后工单：同意退款 / 拒绝（拒绝需填原因） */
async function onTicketHandle(t, approve) {
  let remark = ''
  if (!approve) {
    const { value } = await ElMessageBox.prompt('拒绝后将通知用户，可填写原因便于沟通', '拒绝售后申请', {
      inputPlaceholder: '拒绝原因（可留空）',
      confirmButtonText: '确认拒绝',
      cancelButtonText: '取消',
      type: 'warning'
    })
    remark = (value || '').trim()
  } else {
    await ElMessageBox.confirm(
      `确认同意工单 ${t.ticketNo} 的售后申请？¥${t.applyAmount} 将原路退给用户。`,
      '同意退款',
      { type: 'warning', confirmButtonText: '确认退款', cancelButtonText: '再想想' }
    )
  }
  handlingNo.value = t.ticketNo
  try {
    await merchantHandleAftersale(t.ticketNo, approve ? 'APPROVE' : 'REJECT', remark)
    ElMessage.success(approve ? '已同意退款，款项将原路退回' : '已拒绝该售后申请，已通知用户')
    // 刷新详情（工单状态）与列表（售后处理中标签）
    if (detail.value?.orderNo) {
      const res = await merchantOrderDetail(detail.value.orderNo)
      detail.value = res.data
    }
    await load()
  } finally {
    handlingNo.value = ''
  }
}

/** 发货（已支付 → 已发货，之后物流自动推进到签收） */
async function onShip(row) {
  if (row.coldBlocked) {
    ElMessage.warning('该订单温控异常已暂缓发货，请先联系用户改约或发起退款')
    return
  }
  await ElMessageBox.confirm(`确认对订单 ${row.orderNo} 发货？`, '发货', {
    type: 'warning',
    confirmButtonText: '确认发货',
    cancelButtonText: '取消'
  })
  shippingNo.value = row.orderNo
  try {
    await merchantShip(row.orderNo)
    ElMessage.success('已发货，物流信息已生成')
    await load()
  } finally {
    shippingNo.value = null
  }
}

/** 模拟配送推进一步（演示用：立即补下一个物流节点，走到终节点即已送达） */
async function onSimulate(row) {
  simulatingNo.value = row.orderNo
  try {
    await merchantSimulate(row.orderNo)
    ElMessage.success('已推进一个配送节点')
    await load()
  } catch (e) {
    // 流程已走完等错误由拦截器提示
  } finally {
    simulatingNo.value = null
  }
}

/** 可重派判定：自有渠道 + 未挂骑手 + 待支付/待发货（已发货后骑手已取货，重派无意义） */
function canRedispatch(row) {
  return (
    row.deliveryChannel !== 'PLATFORM' &&
    !row.riderName &&
    (row.status === 'CREATED' || row.status === 'PAID')
  )
}

/** 重新派单：复用调度引擎（四硬门槛+就近+行锁），成功原地替换行数据；失败原因由拦截器透传 */
async function onRedispatch(row) {
  redispatchingNo.value = row.orderNo
  try {
    const res = await merchantRedispatch(row.orderNo)
    const idx = rows.value.findIndex((r) => r.orderNo === row.orderNo)
    if (idx >= 0 && res.data) rows.value[idx] = res.data
    ElMessage.success(`已挂上骑手：${res.data?.riderName || '未知'}`)
    loadCapacity()
  } catch (e) {
    // 仍未挂上的具体原因由拦截器提示（claim 的 detail 已透传）
  } finally {
    redispatchingNo.value = null
  }
}

/** 结构性不可派的一键降级：仅已支付、未挂骑手、自有渠道且无平台运单的单 */
function canFallback(row) {
  return (
    row.status === 'PAID' &&
    row.deliveryChannel !== 'PLATFORM' &&
    !row.riderName &&
    !row.platformShipNo
  )
}

/** 转平台运力：改由平台骑手配送，订单继续履约而不必取消退款 */
async function onFallback(row) {
  fallbackingNo.value = row.orderNo
  try {
    const res = await merchantFallbackToPlatform(row.orderNo)
    const idx = rows.value.findIndex((r) => r.orderNo === row.orderNo)
    if (idx >= 0 && res.data) rows.value[idx] = res.data
    ElMessage.success('已转平台运力，平台骑手将自动取货配送')
    loadCapacity()
  } catch (e) {
    // 平台不可用 / 状态已变更等原因由拦截器透传
  } finally {
    fallbackingNo.value = null
  }
}

/** 骑手上报链接：把令牌链接交给骑手，让真实设备推进状态（替代商家代点「推进配送」） */
async function onReportLink(row) {
  linkingNo.value = row.orderNo
  try {
    const res = await merchantOrderReportLink(row.orderNo)
    // 服务端已按配置附带「外链专码」；此处不再用本机 localStorage 里的全站访问码补齐，
    // 否则骑手链接会重新变成全站通行证（withShareCode 会无条件补码）。
    const url = `${location.origin}${res.data.path}`
    await ElMessageBox.alert(
      `发给骑手，打开即可上报取货/到达/送达（仅对本单有效）：\n\n${url}`,
      '骑手上报链接',
      { confirmButtonText: '复制后可关闭', type: 'info', customClass: 'report-link-box' }
    ).catch(() => {})
    try {
      await navigator.clipboard.writeText(url)
      ElMessage.success('链接已复制到剪贴板')
    } catch (e) {
      ElMessage.info('浏览器未授权剪贴板，请手动长按选中复制')
    }
  } catch (e) {
    // 权限/网络错误由拦截器提示
  } finally {
    linkingNo.value = null
  }
}

/** 开始拣货（写入「拣货中」轨迹；重复点击由后端幂等拦截） */
async function onStartPicking(row) {
  pickingNo.value = row.orderNo
  try {
    await merchantStartPicking(row.orderNo)
    ElMessage.success('已进入拣货作业')
    await load()
  } catch (e) {
    // 已在拣货中等错误由拦截器提示
  } finally {
    pickingNo.value = null
  }
}

/** 拣货完成（写入「已打包」轨迹，等待配送员取货） */
async function onPickingDone(row) {
  packingNo.value = row.orderNo
  try {
    await merchantPickingDone(row.orderNo)
    ElMessage.success('已打包完成，可安排发货')
    await load()
  } catch (e) {
    // 未开始拣货等错误由拦截器提示
  } finally {
    packingNo.value = null
  }
}

/** 导出当前筛选条件下的本店订单：服务端稳定翻页 + 流式生成 CSV（上限 10 万行，超出末尾标注截断） */
async function doExport() {
  const res = await merchantOrdersExport(statusFilter.value)
  const rows = Number(res.headers?.['x-export-rows'] || 0)
  if (rows === 0) {
    ElMessage.info('当前筛选条件下没有可导出的订单')
    return
  }
  const truncated = String(res.headers?.['x-export-truncated'] || '') === 'true'
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  const stamp = `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}`
  const url = URL.createObjectURL(new Blob([res.data], { type: 'text/csv;charset=utf-8;' }))
  const link = document.createElement('a')
  link.href = url
  link.download = `本店订单_${stamp}.csv`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
  if (truncated) {
    ElMessage.warning(
      `已导出 ${rows} 条（已达 100000 条上限，文件末尾已标注截断，请缩小筛选后分批导出）`
    )
  } else {
    ElMessage.success(`已导出 ${rows} 条`)
  }
}
</script>

<style scoped>
/* 通知定位高亮：脉冲 3 次后稳定为浅绿底，配合提示条与滚动定位。
   选择器带 tbody 提升优先级，确保覆盖斑马纹/悬停行的默认底色 */
:deep(.el-table .el-table__body tbody tr.order-locate > td.el-table__cell),
:deep(.el-table .el-table__body tbody tr.order-locate:hover > td.el-table__cell),
:deep(.el-table .el-table__body tbody tr.order-locate.el-table__row--striped > td.el-table__cell) {
  background: var(--brand-green-tint);
  animation: locate-pulse 1s ease-in-out 3;
}
@keyframes locate-pulse {
  0%,
  100% {
    background-color: var(--brand-green-tint);
  }
  50% {
    background-color: var(--amber-pulse);
  }
}
@media (prefers-reduced-motion: reduce) {
  :deep(.el-table .el-table__body tbody tr.order-locate > td.el-table__cell) {
    animation: none;
  }
}
.refund-none {
  color: var(--text-4);
}

/* 平台单发单流水：运单号弱化展示，发单状态用辅助色小字 */
.platform-ship-no {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.platform-status-text {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

/* 收货人与电话合并成一列，给退款/下单时间/操作留出可见宽度 */
.receiver-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}
.result-alert {
  margin-bottom: 10px;
}
.receiver-phone {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.ship-blocked {
  display: inline-block;
  cursor: not-allowed;
}

.cold-contact-tip {
  margin-top: 12px;
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.7;
}

.refund-remark {
  margin-top: 12px;
}

.refund-remark-label {
  font-size: var(--fs-sm);
  color: var(--text-3);
  margin-bottom: 6px;
}

.order-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px solid var(--bg-neutral);
}
.oi-img {
  width: 40px;
  height: 40px;
  object-fit: cover;
  border-radius: 6px;
  flex-shrink: 0;
  border: 1px solid var(--bg-neutral);
}
.oi-emoji {
  font-size: 22px;
  flex-shrink: 0;
}
.oi-info {
  flex: 1;
}
.oi-meta {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
/* 售后工单行（详情抽屉） */
.as-row {
  padding: 10px 12px;
  border: 1px solid var(--border-1);
  border-radius: 8px;
  margin-bottom: 8px;
}
.as-row-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.as-row-type {
  font-weight: 600;
  font-size: var(--fs-sm, 13px);
}
.as-row-no {
  color: var(--text-4);
  font-size: var(--fs-xs, 12px);
}
.as-row-reason {
  margin-top: 6px;
  font-size: var(--fs-sm, 13px);
  color: var(--text-2, #4b5563);
  line-height: 1.6;
}
.as-row-meta {
  margin-top: 4px;
  font-size: var(--fs-xs, 12px);
  color: var(--text-4);
  line-height: 1.6;
}
.oi-sub {
  font-weight: 600;
}
</style>
