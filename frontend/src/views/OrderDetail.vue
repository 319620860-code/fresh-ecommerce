<template>
  <div class="detail-page page-container" v-loading="loading">
    <template v-if="order">
      <el-breadcrumb separator="/" class="breadcrumb">
        <el-breadcrumb-item :to="{ path: '/orders' }">我的订单</el-breadcrumb-item>
        <el-breadcrumb-item>订单详情</el-breadcrumb-item>
      </el-breadcrumb>

      <!-- 跨店合单：一笔账单 + 多张店铺订单（单店铺订单不展示，保持原详情页不变） -->
      <el-card v-if="groupInfo && groupInfo.merchantCount > 1" class="section custom-card group-bill-card">
        <div class="group-bill-head">
          <span class="group-bill-title">合并账单</span>
          <span class="group-bill-no">组号 {{ groupInfo.groupNo }}</span>
          <span class="group-bill-count">{{ groupInfo.merchantCount }} 家店铺 · 一笔支付</span>
          <!-- 待支付阶段只能整单取消：取消一张会让整组永远付不了款 -->
          <el-button v-if="order.status === 'CREATED'" size="small" @click="onCancelGroup"
            >取消整单</el-button
          >
        </div>
        <div class="group-bill-total">
          <span>商品合计 <b>¥{{ format(groupInfo.totalAmount) }}</b></span>
          <span>运费合计 <b>¥{{ format(groupInfo.freightAmount) }}</b></span>
          <span v-if="Number(groupInfo.couponDiscount) > 0"
            >券优惠 -¥{{ format(groupInfo.couponDiscount) }}</span
          >
          <span v-if="Number(groupInfo.memberDiscount) > 0"
            >会员已省 ¥{{ format(groupInfo.memberDiscount) }}（已含在商品价内）</span
          >
          <span v-if="Number(groupInfo.pointsDiscount) > 0"
            >积分 {{ groupInfo.pointsUsed }} 分 -¥{{ format(groupInfo.pointsDiscount) }}</span
          >
          <span class="group-bill-pay">总实付 <b>¥{{ format(groupInfo.payAmount) }}</b></span>
        </div>
        <div class="group-bill-orders">
          <div
            v-for="(sub, idx) in groupInfo.orders"
            :key="sub.orderNo"
            class="group-bill-order"
            :class="{ current: sub.orderNo === order.orderNo }"
            @click="openGroupOrder(sub)"
          >
            <div class="gbo-main">
              <span class="gbo-shop">{{
                sub.merchantName || (sub.merchantId != null ? '店铺 #' + sub.merchantId : '店铺 ' + (idx + 1))
              }}</span>
              <el-tag size="small" :type="sub.status === 'CREATED' ? 'warning' : 'success'" round
                >{{ sub.statusText || label(ORDER_STATUS, sub.status) }}</el-tag
              >
              <el-tag v-if="sub.orderNo === order.orderNo" size="small" effect="plain" round
                >当前子单</el-tag
              >
            </div>
            <div class="gbo-sub">
              <span>订单号 {{ sub.orderNo }}</span>
              <span>实付 ¥{{ format(sub.payAmount) }}</span>
            </div>
          </div>
        </div>
        <div class="group-bill-tip">
          售后、退款按店铺子单分别发起：本页按钮仅作用于「{{
            order.merchantName || '当前店铺'
          }}」这张子单，不影响账单内其他店铺。
        </div>
      </el-card>

      <!-- 订单状态 -->
      <el-card class="section custom-card">
        <div class="status-panel">
          <div class="status-left">
            <el-icon :size="40" :color="statusColor"><component :is="statusIcon" /></el-icon>
            <div>
              <div class="status-text">
                {{ order.statusText }}
                <el-tag
                  v-if="order.deliveryMode === 'HALF_HOUR'"
                  type="success"
                  size="small"
                  effect="dark"
                  round
                  style="margin-left: 6px"
                  ><el-icon><Zap /></el-icon> 半小时达</el-tag
                >
              </div>
              <div class="status-sub">
                <span v-if="order.status === 'CREATED'">请尽快完成支付，超时订单将自动取消</span>
                <span v-else-if="order.status === 'CANCELLED'"
                  >取消原因：{{ order.cancelReason || '用户取消' }}</span
                >
                <span v-else-if="order.status === 'PAID'">商家正在备货，即将发货</span>
                <span v-else-if="order.status === 'SHIPPED'">
                  <template v-if="order.deliveryMode === 'HALF_HOUR' && order.expectedArrivalTime">
                    骑手正在飞速配送，预计 {{ formatArrival(order.expectedArrivalTime) }} 送达
                  </template>
                  <template v-else>商品已发货，请注意查收</template>
                </span>
                <span v-else-if="order.status === 'DELIVERED'">商品已到达，确认收货后完成交易</span>
                <span v-else>订单已完成</span>
              </div>
              <div
                v-if="order.deliveryMode === 'HALF_HOUR' && order.expectedArrivalTime && ['CREATED', 'PAID', 'SHIPPED'].includes(order.status)"
                class="arrival-line"
              >
                <el-icon><Zap /></el-icon> 预计送达：<b>{{ formatArrival(order.expectedArrivalTime) }}</b>
              </div>
              <div v-if="order.refundStatus && order.refundStatus !== 'NONE'" class="refund-line">
                <b>{{ order.refundStatusText }}</b>
                <template v-if="order.refundStatus === 'APPLIED'">（退款原因：{{ order.refundReason }}，等待商家审核）</template>
                <template v-else-if="order.refundStatus === 'REJECTED'"
                  >（驳回原因：{{ order.refundAuditRemark || '无' }}，可修改原因后再次申请）</template
                >
                <template v-else-if="order.refundStatus === 'REFUNDED'"
                  >（退款单号：{{ order.refundNo }}，退款金额 ¥{{ format(order.refundAmount) }}，{{ formatTime(order.refundTime, '') }} 原路退回）</template
                >
                <template v-else-if="order.refundStatus === 'PARTIAL_REFUNDED'"
                  >（已部分退款 ¥{{ format(order.partialRefundAmount) }}，订单其余商品继续履约）</template
                >
              </div>
              <div
                v-if="order.slaStatus && order.slaStatus !== 'NORMAL'"
                class="sla-badge"
                :class="'sla-' + order.slaStatus.toLowerCase()"
              >
                <template v-if="order.slaStatus === 'ON_TIME'"><el-icon><CircleCheckFilled /></el-icon> 履约准时</template>
                <template v-else-if="order.slaStatus === 'LATE'"><el-icon><WarningFilled /></el-icon> 迟到 {{ order.delayMinutes }} 分钟送达</template>
                <template v-else-if="order.slaStatus === 'AT_RISK'"
                  ><el-icon><WarningFilled /></el-icon> 在途已超预计送达 {{ order.delayMinutes }} 分钟</template
                >
              </div>
            </div>
          </div>
          <div class="status-actions">
            <el-button v-if="order.status === 'CREATED'" size="small" @click="$router.push('/orders')"
              >稍后支付</el-button
            >
            <el-button v-if="order.status === 'CREATED'" size="small" class="pay-btn" @click="onPay"
              >立即支付</el-button
            >
            <!-- P1-3：已支付未发货可自主取消（原路退款） -->
            <!-- 已开始拣货后后端不再允许直接取消（与商家端、后端守卫同口径） -->
            <el-button
              v-if="order.status === 'PAID' && !order.shipTime && !order.pickingStarted && !['APPLIED', 'APPROVED'].includes(order.refundStatus)"
              size="small"
              @click="onCancelUnshipped"
              >取消并退款</el-button
            >
            <el-button v-if="order.status === 'DELIVERED'" type="primary" size="small" @click="onReceive"
              >确认收货</el-button
            >
            <el-button v-if="canRefund" size="small" @click="onRefundApply">{{
              order.refundStatus === 'REJECTED' ? '再次申请退款' : '申请退款'
            }}</el-button>
            <!-- P3-1：只退其中几件（部分退款），订单其余商品继续履约 -->
            <el-button
              v-if="canRefund && order.items && order.items.length"
              size="small"
              @click="openPartial"
              >部分退款</el-button
            >
            <!-- D1：售后工单（结构化举证 + 小额极速赔自动退） -->
            <el-button v-if="canAfterSale" size="small" type="warning" plain @click="openAfterSale"
              >申请售后</el-button
            >
            <!-- P3-3：电子发票 -->
            <el-button v-if="canInvoice" size="small" @click="openInvoice">{{
              invoice ? '查看发票' : '申请开票'
            }}</el-button>
            <!-- 兜底：联系平台（热线 + 在线介入工单） -->
            <el-button v-if="canEscalate" size="small" plain @click="openEscalate()">联系平台</el-button>
          </div>
        </div>
      </el-card>

      <!-- 支付后温控异常：商家暂缓发货，给出可无责退出/改约的说明 -->
      <el-alert
        v-if="order.coldBlocked && order.status === 'PAID'"
        class="cold-hold-alert"
        type="warning"
        show-icon
        :closable="false"
        title="因温控异常暂缓发货，商家正在复检"
      >
        <div class="cold-hold-body">
          <span v-if="order.coldHold">
            「{{ order.coldHold.productName }}」最近采样 {{ order.coldHold.temp }}℃（合规区间
            {{ order.coldHold.zoneMin }}~{{ order.coldHold.zoneMax }}℃）。
          </span>
          <span>超时未发货可无责取消并全额退款，也可在订单页联系商家改约配送时间。</span>
        </div>
      </el-alert>

      <!-- 运输途中冷链超温：已启动品质保障，提供赔付入口 -->
      <el-alert
        v-if="order.coldAbnormal"
        class="cold-abnormal-alert"
        type="error"
        show-icon
        :closable="false"
        title="运输途中冷链温度异常，平台已启动品质保障"
      >
        <div class="cold-hold-body">
          <span>该订单在运输途中出现超温，可能影响商品品质。您可申请品质赔付，平台将优先审核并原路退款。</span>
          <el-button
            v-if="canRefund"
            type="danger"
            size="small"
            :loading="qualitySubmitting"
            style="margin-top: 8px"
            @click="onQualityCompensation"
          >申请品质赔付</el-button>
        </div>
      </el-alert>

      <!-- 平台介入：处理中进度 / 严重超时 / 退款被拒 / 售后被拒 的兜底入口 -->
      <el-alert
        v-if="platformActive"
        class="platform-alert"
        type="info"
        show-icon
        :closable="false"
        :title="`平台已介入 · ${platformActive.statusText}`"
      >
        <div class="platform-alert-body">
          <span>
            工单 {{ platformActive.ticketNo }}（{{ platformActive.typeText }}）已受理，平台将在 24
            小时内核实并反馈处理结果。
          </span>
          <span v-if="platformActive.handleRemark">处理说明：{{ platformActive.handleRemark }}</span>
        </div>
      </el-alert>
      <el-alert
        v-if="severeDelay"
        class="platform-alert"
        type="warning"
        show-icon
        :closable="false"
        :title="`配送严重超时 ${delayMinutesNow} 分钟`"
      >
        <div class="platform-alert-body">
          <span>已超出承诺送达时间，如商家未给出处理方案，可申请平台介入核实。</span>
          <el-button v-if="!platformActive" link type="primary" @click="openEscalate('DELAY')"
            >申请平台介入</el-button
          >
        </div>
      </el-alert>
      <el-alert
        v-if="order.refundStatus === 'REJECTED'"
        class="platform-alert"
        type="warning"
        show-icon
        :closable="false"
        title="退款申请已被商家驳回"
      >
        <div class="platform-alert-body">
          <span>驳回原因：{{ order.refundAuditRemark || '商家未填写' }}。如对结果有异议，可申请平台核实。</span>
          <el-button v-if="!platformActive" link type="primary" @click="openEscalate('REFUND_REJECTED')"
            >申请平台介入</el-button
          >
        </div>
      </el-alert>
      <el-alert
        v-if="rejectedAfterSale"
        class="platform-alert"
        type="warning"
        show-icon
        :closable="false"
        title="售后申请已被商家拒绝"
      >
        <div class="platform-alert-body">
          <span>工单 {{ rejectedAfterSale.ticketNo }}：{{ rejectedAfterSale.handleRemark || '商家未填写原因' }}。</span>
          <el-button v-if="!platformActive" link type="primary" @click="openEscalate('AFTERSALE_REJECTED')"
            >申请平台介入</el-button
          >
        </div>
      </el-alert>

      <!-- 配送进度可视化地图（矢量轨迹，无第三方地图瓦片） -->
      <el-card class="section custom-card">
        <template #header>
          <div class="trace-header">
            <span>配送进度</span>
            <el-tag
              v-if="order.deliveryType === 'COLD_CHAIN'"
              type="primary"
              size="small"
              effect="plain"
              round
              >冷链温控</el-tag
            >
            <span class="courier-strip">
              <span class="courier-name">鲜达冷链</span>
              <span class="courier-no">{{ order.orderNo }}</span>
              <el-button link size="small" @click="copyOrderNo">复制</el-button>
            </span>
          </div>
        </template>
        <DeliveryTrackMap
          :status="order.status"
          :dest-city="destCity"
          :origin-label="originLabel"
          :head-text="trackHead"
          :eta-caption="etaCaption"
          :eta-text="trackEta"
          :progress="trackProgress"
          :dispatch="dispatchInfo"
        />
      </el-card>

      <!-- 物流进度（简化流程条） -->
      <el-card class="section custom-card">
        <template #header><span>订单进度</span></template>
        <!-- 已取消（含退款关单）：不再渲染发货/收货节点，避免“已取消 + 已收货”自相矛盾 -->
        <el-steps
          v-if="order.status === 'CANCELLED'"
          :active="order.payTime ? (order.refundTime ? 3 : 2) : 1"
          align-center
          finish-status="success"
          process-status="error"
        >
          <el-step title="提交订单" :description="order.createdAt" />
          <el-step title="支付" :description="order.payTime || '未支付'" />
          <el-step
            :title="order.refundTime ? '退款完成' : '订单关闭'"
            :description="order.refundTime || order.cancelReason || '已取消'"
          />
        </el-steps>
        <el-steps v-else :active="stepActive" align-center finish-status="success">
          <el-step title="提交订单" :description="order.createdAt" />
          <el-step title="支付" :description="order.payTime || '待支付'" />
          <el-step title="发货" :description="order.shipTime || '待发货'" />
          <el-step title="收货" :description="order.receiveTime || '待收货'" />
          <el-step title="完成" description="交易完成" />
        </el-steps>
      </el-card>

      <!-- 智能配送调度（论文 4.4：地理围栏 + 就近骑手 + 简化 ETA） -->
      <el-card
        class="section custom-card"
        v-if="order.deliveryDistanceKm != null || order.etaMinutes != null || order.riderName"
      >
        <template #header>
          <div class="dispatch-head">
            <span>智能配送调度</span>
            <el-tag size="small" type="success" effect="plain" round>地理围栏 · 就近骑手</el-tag>
            <el-tag
              v-if="dispatchInfo && dispatchInfo.route"
              size="small"
              type="primary"
              effect="plain"
              round
              >高德路径规划</el-tag
            >
          </div>
        </template>
        <div class="dispatch-grid">
          <div class="dispatch-item" v-if="order.deliveryDistanceKm != null">
            <el-icon class="d-icon" :size="26"><Location /></el-icon>
            <div class="d-body">
              <div class="d-value num">{{ order.deliveryDistanceKm }}<small> km</small></div>
              <div class="d-label">门店直线距离</div>
            </div>
          </div>
          <div class="dispatch-item" v-if="order.etaMinutes != null">
            <el-icon class="d-icon" :size="26"><Timer /></el-icon>
            <div class="d-body">
              <div class="d-value num">{{ order.etaMinutes }}<small> 分钟</small></div>
              <div class="d-label">预计送达时长</div>
            </div>
          </div>
          <div class="dispatch-item" v-if="order.riderName">
            <el-icon class="d-icon" :size="26"><Van /></el-icon>
            <div class="d-body">
              <div class="d-value">{{ order.riderName }}</div>
              <div class="d-label">{{ riderOnWay ? '配送骑手（在途）' : '已调度骑手 · 待发货出发' }}</div>
              <el-button
                v-if="order.riderPhone"
                class="rider-contact-btn"
                size="small"
                type="success"
                plain
                round
                @click="openRiderContact"
                >联系骑手</el-button
              >
            </div>
          </div>
          <div class="dispatch-item" v-if="dispatchInfo && dispatchInfo.route">
            <el-icon class="d-icon" :size="26"><Guide /></el-icon>
            <div class="d-body">
              <div class="d-value num">
                {{ dispatchInfo.route.distanceKm }}<small> km</small>
              </div>
              <div class="d-label">高德驾车里程</div>
            </div>
          </div>
          <div class="dispatch-item" v-if="dispatchInfo && dispatchInfo.route">
            <el-icon class="d-icon" :size="26"><Timer /></el-icon>
            <div class="d-body">
              <div class="d-value num">
                {{ dispatchInfo.route.durationMinutes }}<small> 分钟</small>
              </div>
              <div class="d-label">驾车用时（实时路况）</div>
            </div>
          </div>
        </div>
      </el-card>

      <!-- 物流轨迹（发货后展示） -->
      <el-card class="section custom-card" v-if="traces.length">
        <template #header>
          <div class="trace-header">
            <span>物流轨迹</span>
            <el-tag
              v-if="order.deliveryType === 'COLD_CHAIN'"
              type="primary"
              size="small"
              effect="plain"
              round
              >冷链温控</el-tag
            >
          </div>
        </template>
        <el-timeline>
          <el-timeline-item
            v-for="trace in traces"
            :key="trace.id"
            :timestamp="formatTraceTime(trace.traceTime)"
            placement="top"
            :type="trace.status === 'WARN' || trace.node === '温控异常' ? 'danger' : (trace.node === '已签收' ? 'success' : 'primary')"
          >
            <div class="trace-node" :class="{ 'trace-warn': trace.status === 'WARN' || trace.node === '温控异常' }">{{ trace.node }}</div>
            <div class="trace-desc">{{ trace.description }}</div>
            <div class="trace-meta">
              <span>{{ trace.location }}</span>
              <span v-if="trace.coldTemp != null" class="trace-temp">冷藏温度 {{ trace.coldTemp }}℃</span>
            </div>
          </el-timeline-item>
        </el-timeline>
      </el-card>

      <!-- 冷链全程温度（订单/运单绑定，发货后由在途探针持续采样） -->
      <el-card class="section custom-card" v-if="order.deliveryType === 'COLD_CHAIN'">
        <template #header>
          <div class="trace-header">
            <span>冷链温控追溯</span>
            <el-tag size="small" type="primary" effect="plain" round>
              {{ order.waybillNo ? `运单 ${order.waybillNo}` : '待发货生成运单' }}
            </el-tag>
            <span class="cold-toggle-spacer" />
            <el-button
              v-if="coldChainRecords.length > COLD_FOLD"
              link
              type="primary"
              size="small"
              @click="coldExpanded = !coldExpanded"
              >{{ coldExpanded ? '收起' : `展开全部 ${coldChainRecords.length} 条` }}</el-button
            >
          </div>
        </template>
        <el-alert
          v-if="!coldChainRecords.length"
          type="info"
          :closable="false"
          show-icon
          title="暂无在途温度记录：发货后 IoT 探针将按运单持续采样（每 5 分钟）"
        />
        <el-table v-else :data="coldTableData" size="small" stripe empty-text="暂无冷链温控采样：该订单可能不是冷链配送，或采样数据尚未回传">
          <el-table-column label="采样时间" min-width="160">
            <template #default="{ row }">{{ formatTraceTime(row.recordedAt) }}</template>
          </el-table-column>
          <el-table-column label="商品" min-width="140">
            <template #default="{ row }">{{ productName(row.productId) }}</template>
          </el-table-column>
          <el-table-column label="温区" width="110">
            <template #default="{ row }">{{ zoneText(row.zone) }}</template>
          </el-table-column>
          <el-table-column label="节点" width="100">
            <template #default="{ row }">{{ row.node || '—' }}</template>
          </el-table-column>
          <el-table-column label="温度" width="100">
            <template #default="{ row }">
              <span :class="row.status === 'WARN' ? 'temp-warn' : 'temp-ok'">{{ row.temp }}℃</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'WARN' ? 'danger' : 'success'" effect="plain">
                {{ row.status === 'WARN' ? '超温' : '正常' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="100">
            <template #default="{ row }">{{ sourceText(row.source) }}</template>
          </el-table-column>
        </el-table>
        <div v-if="coldChainRecords.length > COLD_FOLD" class="cold-more">
          <el-button link type="primary" size="small" @click="coldExpanded = !coldExpanded">
            {{ coldExpanded ? '收起' : `查看全部 ${coldChainRecords.length} 条采样记录` }}
          </el-button>
          <span class="cold-more-hint">仅展示最新 {{ COLD_FOLD }} 条，点击展开完整追溯</span>
        </div>
      </el-card>

      <!-- P3-1 部分退款：只退选中的几件，订单其余商品继续履约 -->
      <el-dialog v-model="partialVisible" title="部分退款" width="620px" append-to-body>
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="只退选中的商品件数，订单其余商品照常配送；退款额按实付比例分摊（运费不退）"
        />
        <div class="refund-pick-list">
          <div v-for="item in order.items" :key="item.id" class="refund-pick">
            <span class="refund-pick-name">{{ item.productName }}</span>
            <span class="refund-pick-meta">¥{{ format(item.price) }} × {{ item.quantity }}</span>
            <el-input-number
              v-model="refundQty[item.id]"
              :min="0"
              :max="item.quantity"
              size="small"
              controls-position="right"
            />
          </div>
        </div>
        <el-form label-width="80px" class="refund-form">
          <el-form-item label="退款原因">
            <el-input v-model="partialReason" placeholder="如：其中两件已变质" />
          </el-form-item>
        </el-form>
        <div class="refund-total">
          预计退款金额：<b>¥{{ partialEstimate }}</b>
          <span class="refund-hint">（最终以商家审核为准）</span>
        </div>
        <template #footer>
          <el-button @click="partialVisible = false">取消</el-button>
          <el-button type="primary" :loading="partialSubmitting" @click="submitPartial"
            >提交申请</el-button
          >
        </template>
      </el-dialog>

      <!-- D1 售后工单弹窗 -->
      <el-dialog v-model="afterSaleVisible" title="申请售后" width="600px" append-to-body>
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="上传凭证且预估金额 ≤ ¥50 可走「极速赔」自动审核并原路退款；无凭证、超额或 7 日内次数/金额超限将转商家人工处理，商家超时不处理系统将自动同意退款"
          style="margin-bottom: 12px"
        />
        <el-form label-width="88px">
          <el-form-item label="问题类型" required>
            <el-radio-group v-model="afterSaleForm.type">
              <el-radio-button v-for="t in afterSaleTypes" :key="t.value" :label="t.value">{{
                t.label
              }}</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="售后商品">
            <el-select
              v-model="afterSaleForm.orderItemId"
              placeholder="选择要售后的商品（不选 = 整单）"
              clearable
              style="width: 100%"
            >
              <el-option
                v-for="item in order.items"
                :key="item.id"
                :label="`${item.productName}（¥${format(item.price)} × ${item.quantity}）`"
                :value="item.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item v-if="afterSaleForm.orderItemId" label="涉及件数">
            <el-input-number
              v-model="afterSaleForm.quantity"
              :min="1"
              :max="maxAfterSaleQty"
              :precision="0"
            />
          </el-form-item>
          <!-- D2 缺重补差：选了「缺重少称」时要求填写实测实重，系统按缺重比例自动核算补差 -->
          <el-form-item v-if="afterSaleForm.type === 'WEIGHT'" label="实测实重" required>
            <el-input-number
              v-model="afterSaleForm.actualWeight"
              :min="1"
              :max="100000"
              :precision="0"
              placeholder="如 540"
            />
            <span class="evidence-tip" style="margin-left: 10px"
              >克（g）。实重低于「标重 ×（1 − 允许偏差）」时按缺重比例补差。商家已称重时以商家记录为准，双方偏差超 5% 转人工核实；商家未称重需上传电子秤读数照片才能自动赔付</span
            >
          </el-form-item>
          <el-form-item label="问题描述" required>
            <el-input
              v-model="afterSaleForm.reason"
              type="textarea"
              :rows="3"
              maxlength="500"
              show-word-limit
              placeholder="请描述商品状态、发现问题的时间等细节（10~500 字），如：紫薯表面大面积霉斑，今早蒸制时发现"
            />
          </el-form-item>
          <el-form-item label="凭证图片">
            <el-upload
              v-model:file-list="afterSaleFiles"
              list-type="picture-card"
              accept="image/jpeg,image/png,image/webp,application/pdf"
              :limit="6"
              :http-request="onEvidenceUpload"
              :on-remove="onEvidenceRemove"
              :on-exceed="onEvidenceExceed"
            >
              <el-icon><Plus /></el-icon>
            </el-upload>
            <div class="evidence-tip">
              最多 6 张，JPG / PNG / WebP，单张 ≤5MB。
              <b>无凭证或超出极速赔额度将由商家人工审核</b>（不会自动退款）；缺重少称建议上传电子秤读数照片，商家已称重时以商家记录为准
            </div>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="afterSaleVisible = false">取消</el-button>
          <el-button type="primary" :loading="afterSaleSubmitting" @click="submitAfterSale"
            >提交售后</el-button
          >
        </template>
      </el-dialog>

      <!-- P3-3 电子发票 -->
      <el-dialog v-model="invoiceVisible" title="电子发票" width="540px" append-to-body>
        <template v-if="invoice">
          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="发票号码">{{
              invoice.invoiceNo || (invoice.status === 'CANCELLED' ? '—' : '待开票')
            }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{
              invoiceStatusText(invoice)
            }}</el-descriptions-item>
            <el-descriptions-item label="抬头">{{ invoice.title }}</el-descriptions-item>
            <el-descriptions-item v-if="invoice.taxNo" label="税号">{{
              invoice.taxNo
            }}</el-descriptions-item>
            <el-descriptions-item label="金额">¥{{ format(invoice.amount) }}</el-descriptions-item>
            <el-descriptions-item label="申请时间">{{
              invoice.applyTime
            }}</el-descriptions-item>
          </el-descriptions>
          <el-alert
            v-if="invoice.status === 'APPLIED'"
            type="warning"
            :closable="false"
            style="margin-top: 12px"
            title="发票正在开具中，通常 1 个工作日内可查看"
          />
        </template>
        <el-form v-else label-width="96px">
          <el-form-item label="抬头类型">
            <el-radio-group v-model="invoiceForm.type">
              <el-radio value="PERSONAL">个人</el-radio>
              <el-radio value="COMPANY">企业</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="发票抬头">
            <el-input v-model="invoiceForm.title" placeholder="个人填姓名，企业填公司全称" />
          </el-form-item>
          <el-form-item v-if="invoiceForm.type === 'COMPANY'" label="纳税人识别号">
            <el-input v-model="invoiceForm.taxNo" placeholder="统一社会信用代码" />
          </el-form-item>
          <el-form-item label="开票内容">
            <el-input v-model="invoiceForm.content" />
          </el-form-item>
          <el-form-item label="开票金额">
            <span class="invoice-amount">¥{{ format(invoiceAmount) }}</span>
            <span class="refund-hint">（实付减去已退款）</span>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="invoiceVisible = false">{{ invoice ? '关闭' : '取消' }}</el-button>
          <el-button
            v-if="!invoice"
            type="primary"
            :loading="invoiceSubmitting"
            @click="submitInvoice"
            >提交申请</el-button
          >
        </template>
      </el-dialog>

      <!-- 联系配送骑手：本单专属隐私保护号，可一键拨打 / 复制，不再只给一串掩码 -->
      <el-dialog v-model="riderContactVisible" title="联系配送骑手" width="480px" append-to-body>
        <div class="rc-rider">
          <div class="rc-avatar"><el-icon :size="24"><Van /></el-icon></div>
          <div>
            <div class="rc-name">{{ order?.riderName || '本单骑手' }}</div>
            <div class="rc-status">{{ riderOnWay ? '正在配送本单' : '已调度，待发货出发' }}</div>
          </div>
        </div>
        <div class="rc-phone-label">本单专属联系号码</div>
        <div class="rc-phone">{{ riderPhone }}</div>
        <el-alert class="rc-tip" type="info" show-icon :closable="false" title="这是平台分配的隐私保护号">
          <div>仅在本单配送期间有效，可直接拨打；拨通后报订单号后四位即可，不会泄露骑手私人联系方式。</div>
        </el-alert>
        <div class="rc-fallback">
          号码不通或骑手未接？可点「联系平台」由客服协助转达（400-800-1234）。
        </div>
        <template #footer>
          <el-button @click="copyRiderPhone">复制号码</el-button>
          <a class="rc-call-link" :href="`tel:${riderPhone}`">
            <el-button type="success">一键拨打</el-button>
          </a>
        </template>
      </el-dialog>

      <!-- 联系平台 / 申请介入 -->
      <el-dialog v-model="escalateVisible" title="联系平台" width="580px" append-to-body>
        <div class="escalate-hotline">
          <div>
            <div class="eh-label">平台客服热线</div>
            <div class="eh-phone">400-800-1234</div>
          </div>
          <div class="eh-time">服务时间 9:00-21:00<br />热线繁忙时建议提交在线介入</div>
        </div>
        <el-alert
          v-if="platformActive"
          type="info"
          show-icon
          :closable="false"
          :title="`工单 ${platformActive.ticketNo} 正在处理中`"
          style="margin-bottom: 14px"
        >
          <div>
            {{ platformActive.typeText }} · {{ platformActive.statusText }}。平台将在 24
            小时内核实并反馈结果，请勿重复提交。
          </div>
        </el-alert>
        <el-form v-else label-width="88px">
          <el-form-item label="订单编号">
            <span class="escalate-order-no">{{ order?.orderNo }}</span>
          </el-form-item>
          <el-form-item label="问题类型">
            <el-select v-model="escalateForm.type" style="width: 100%">
              <el-option
                v-for="t in escalateTypes"
                :key="t.value"
                :label="t.label"
                :value="t.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item v-if="escalateEstimate > 0" label="退款预估">
            <span class="escalate-estimate">¥{{ format(escalateEstimate) }}</span>
            <span class="escalate-hint">最终金额由平台核实后确定</span>
          </el-form-item>
          <el-form-item label="联系电话">
            <el-input
              v-model="escalateForm.contactPhone"
              maxlength="11"
              placeholder="默认使用收货手机号"
            />
          </el-form-item>
          <el-form-item label="问题描述" required>
            <el-input
              v-model="escalateForm.reason"
              type="textarea"
              :rows="4"
              maxlength="500"
              show-word-limit
              placeholder="请描述具体情况（至少 10 个字），便于平台快速核实"
            />
          </el-form-item>
        </el-form>
        <div v-if="!platformActive" class="escalate-tip">
          提交后商家会收到平台介入提醒；平台将在 24 小时内给出处理结果。
        </div>
        <template #footer>
          <el-button @click="escalateVisible = false">{{ platformActive ? '关闭' : '取消' }}</el-button>
          <el-button
            v-if="!platformActive"
            type="primary"
            :loading="escalateSubmitting"
            @click="submitEscalate"
            >提交介入申请</el-button
          >
        </template>
      </el-dialog>

      <!-- 商品明细 -->
      <el-card class="section custom-card">
        <template #header><span>商品明细</span></template>
        <div v-for="item in order.items" :key="item.id" class="goods-row">
          <div class="goods-img" :class="imgClass(item)" @click="$router.push(`/product/${item.productId}`)">
            <LazyImg :src="item.productImage" class="prod-img" alt="" />
          </div>
          <div class="goods-info">
            <div class="goods-name" @click="$router.push(`/product/${item.productId}`)">
              {{ item.productName }}
            </div>
            <!-- 规格快照：下单时的规格名与标重，后端已返回但历史页面未展示 -->
            <div v-if="item.specName" class="goods-spec">
              规格：{{ item.specName }}<template v-if="item.specWeight"> · 标重 {{ item.specWeight }}g</template>
            </div>
            <div class="goods-tags">
              <el-tag :type="freshnessType(item.freshnessLevel)" size="small" round>{{
                freshnessText(item.freshnessLevel)
              }}</el-tag>
            </div>
            <!-- 行级优惠明细（来源 + 金额）：金额已含在成交单价内，不做二次减法 -->
            <div v-if="promoLinesOf(item).length" class="goods-promo">
              <span class="goods-promo-label">本行优惠（已含在成交价内）：</span>
              <span
                v-for="p in promoLinesOf(item)"
                :key="p.promoType + '-' + (p.promoRefId || '')"
                class="goods-promo-item"
              >
                {{ p.label }} ¥{{ format(p.amount) }}<template v-if="p.promoRefId">（单据 #{{ p.promoRefId }}）</template>
              </span>
            </div>
          </div>
          <div class="goods-price">¥{{ format(item.price) }}</div>
          <div class="goods-qty">x{{ item.quantity }}</div>
          <div class="goods-subtotal">¥{{ format(item.subtotal) }}</div>
          <div class="goods-action">
            <template v-if="canReview">
              <el-button v-if="reviewedItemIds.has(item.id)" size="small" text disabled>已评价</el-button>
              <el-button v-else size="small" type="primary" text @click="onOpenReview(item)">评价</el-button>
            </template>
          </div>
        </div>
      </el-card>

      <!-- 保鲜与食用建议：按保质期/温层排出先吃顺序（对标盒马 AI 冰箱场景） -->
      <el-card
        v-if="storageAdvice && storageAdvice.items && storageAdvice.items.length"
        class="section custom-card"
      >
        <template #header>
          <div class="trace-header">
            <span>保鲜与食用建议</span>
            <el-tag size="small" type="success" effect="plain" round>先吃顺序</el-tag>
            <el-button
              size="small"
              round
              class="storage-remind-btn"
              :loading="reminding"
              @click="sendStorageReminder"
              >提醒我</el-button
            >
          </div>
        </template>
        <div class="storage-summary">{{ storageAdvice.summary }}</div>
        <div v-for="it in storageAdvice.items" :key="it.productId" class="storage-row">
          <span class="storage-order">第 {{ it.eatOrder }} 吃</span>
          <span class="storage-name">{{ it.productName }}</span>
          <el-tag size="small" effect="plain">{{
            it.freshnessLevel === 'FROZEN' ? '冷冻' : it.freshnessLevel === 'COLD' ? '冰鲜' : '生鲜'
          }}</el-tag>
          <span class="storage-life">保质期 {{ it.shelfLifeDays }} 天</span>
          <span class="storage-tip">{{ it.storageTip }}</span>
        </div>
      </el-card>

      <!-- 退款进度：申请 → 商家审核 → 退款到账（驳回时展示平台介入节点） -->
      <el-card v-if="refundProgress && refundProgress.hasRefund" class="section custom-card">
        <template #header>
          <div class="trace-header">
            <span>退款进度</span>
            <el-tag
              size="small"
              :type="
                refundProgress.status === 'REJECTED'
                  ? 'danger'
                  : refundProgress.status === 'REFUNDED'
                    ? 'success'
                    : 'warning'
              "
              effect="plain"
              round
              >{{ refundProgress.statusText }}</el-tag
            >
          </div>
        </template>
        <div class="refund-meta">
          退款单 {{ refundProgress.refundNo }} ·
          {{ refundProgress.kind === 'FULL' ? '整单退款' : '部分退款' }} ¥{{
            format(refundProgress.amount)
          }}
        </div>
        <div class="refund-timeline">
          <div
            v-for="n in refundProgress.timeline"
            :key="n.key"
            class="refund-node"
            :class="'is-' + n.state.toLowerCase()"
          >
            <span class="refund-dot"></span>
            <div class="refund-body">
              <div class="refund-title">
                {{ n.title }}
                <span v-if="n.time" class="refund-time">{{ n.time }}</span>
              </div>
              <div class="refund-detail">{{ n.detail }}</div>
            </div>
          </div>
        </div>
      </el-card>

      <!-- 菜谱灵感：按本单食材匹配，缺料一键加购（对标叮咚「菜谱 × 食材」） -->
      <el-card
        v-if="recipeData && recipeData.recipes && recipeData.recipes.length"
        class="section custom-card"
      >
        <template #header>
          <div class="trace-header">
            <span>菜谱灵感</span>
            <el-tag size="small" effect="plain" round>按本单食材匹配</el-tag>
          </div>
        </template>
        <div class="recipe-grid">
          <div v-for="r in recipeData.recipes" :key="r.id" class="recipe-card">
            <div class="recipe-head">
              <span class="recipe-emoji">{{ r.emoji }}</span>
              <span class="recipe-name">{{ r.name }}</span>
            </div>
            <div class="recipe-meta">
              <el-tag size="small" effect="plain" round>{{ r.scene }}</el-tag>
              <span class="recipe-time">{{ r.timeMinutes }} 分钟 · {{ r.difficulty }}</span>
            </div>
            <div v-if="r.matched && r.matched.length" class="recipe-line">
              用到：<span v-for="m in r.matched" :key="m" class="chip">{{ m }}</span>
            </div>
            <div v-if="r.missing && r.missing.length" class="recipe-line">
              缺：
              <span
                v-for="m in r.missing"
                :key="m.name"
                class="chip missing"
                :class="{ buyable: m.productId }"
                @click="m.productId && addMissingIngredient(m)"
              >
                {{ m.name }}<template v-if="m.productId"> + 加购</template>
              </span>
            </div>
            <ol class="recipe-steps">
              <li v-for="(s, i) in r.steps" :key="i">{{ s }}</li>
            </ol>
          </div>
        </div>
      </el-card>

      <!-- D1：售后记录 -->      <el-card v-if="afterSaleTickets.length" class="section custom-card">
        <template #header><span>售后记录</span></template>
        <div v-for="t in afterSaleTickets" :key="t.id" class="aftersale-row">
          <div class="as-title">
            <el-tag
              size="small"
              :type="t.status === 'REFUNDED' ? 'success' : t.status === 'PENDING' ? 'warning' : 'info'"
              >{{ t.statusText }}</el-tag
            >
            <span class="as-type">{{ t.typeText }}</span>
            <span class="as-product">{{ t.productName }} × {{ t.quantity }}</span>
            <el-tag v-if="t.autoApproved" type="success" size="small" effect="plain" round>极速赔</el-tag>
            <el-tag v-else-if="t.riskFlag" type="info" size="small" effect="plain" round>人工处理</el-tag>
          </div>
          <div class="as-reason">{{ t.reason }}</div>
          <!-- D2 缺重公示：标重 / 实重 / 补差金额，一处看全 -->
          <div v-if="t.type === 'WEIGHT' && t.specWeight" class="as-remark">
            标重 {{ t.specWeight }}g · 实重 {{ t.actualWeight ?? '--' }}g<template v-if="t.refundDiff != null && t.refundDiff > 0"> · 已退补差 ¥{{ format(t.refundDiff) }}</template>
          </div>
          <div class="as-meta">
            工单号 {{ t.ticketNo }} · 预估 ¥{{ format(t.applyAmount) }} · {{ formatTraceTime(t.createdAt) }}
            <template v-if="t.refundNo"> · 退款单号 {{ t.refundNo }}</template>
          </div>
          <div v-if="t.handleRemark" class="as-remark">处理备注：{{ t.handleRemark }}</div>
          <div v-if="t.evidenceUrls && t.evidenceUrls.length" class="as-evidence">
            <template v-for="(u, i) in t.evidenceUrls" :key="i">
              <a v-if="/\.pdf$/i.test(u)" :href="u" target="_blank" class="as-evidence-pdf">
                <span class="pdf-badge">PDF</span> 查看凭证文档
              </a>
              <el-image
                v-else
                :src="u"
                :preview-src-list="t.evidenceUrls.filter(x => !/\.pdf$/i.test(x))"
                fit="cover"
                class="as-evidence-img"
              />
            </template>
          </div>
        </div>
      </el-card>

      <!-- 平台介入记录 -->
      <el-card v-if="platformTickets.length" class="section custom-card">
        <template #header><span>平台介入记录</span></template>
        <div v-for="t in platformTickets" :key="t.id" class="platform-ticket-row">
          <div class="pt-title">
            <el-tag
              size="small"
              :type="
                t.status === 'RESOLVED_REFUND'
                  ? 'success'
                  : t.status === 'REJECTED'
                    ? 'info'
                    : 'warning'
              "
              >{{ t.statusText }}</el-tag
            >
            <span class="pt-type">{{ t.typeText }}</span>
            <span class="pt-no">工单 {{ t.ticketNo }}</span>
          </div>
          <div class="pt-reason">{{ t.reason }}</div>
          <div class="pt-meta">
            提交时间 {{ formatTraceTime(t.createdAt) }}
            <template v-if="t.refundAmount > 0"> · 平台核算 ¥{{ format(t.refundAmount) }}</template>
            <template v-if="t.refundNo"> · 退款单号 {{ t.refundNo }}</template>
            <template v-if="t.slaDeadline"> · 处理时限 {{ formatTraceTime(t.slaDeadline) }}</template>
          </div>
          <div v-if="t.handleRemark" class="pt-remark">平台处理说明：{{ t.handleRemark }}</div>
        </div>
      </el-card>

      <!-- 订单信息 -->
      <el-card class="section custom-card">
        <template #header><span>订单信息</span></template>
        <div class="info-grid">
          <div class="info-item">
            <span class="label">订单编号</span><span>{{ order.orderNo }}</span>
          </div>
          <div class="info-item">
            <span class="label">下单时间</span><span>{{ formatTime(order.createdAt) }}</span>
          </div>
          <div class="info-item">
            <span class="label">配送方式</span><span>{{ order.deliveryTypeText }}</span>
          </div>
          <!-- D4 履约承诺分层：预计到达 + 超时自动兑付（有运费退运费，免运费赔券） -->
          <div v-if="order.expectedArrivalTime" class="info-item">
            <span class="label">承诺送达</span>
            <span
              >{{ formatTime(order.expectedArrivalTime) }}
              <el-tag size="small" type="warning" effect="plain" style="margin-left: 6px">{{
                Number(order.freightAmount) > 0 ? '超时自动退配送费' : '本单免运费，超时自动赔券'
              }}</el-tag
              ></span
            >
          </div>
          <div class="info-item">
            <span class="label">收货人</span><span>{{ order.receiverName }} {{ maskPhone(order.receiverPhone) }}</span>
          </div>
          <div class="info-item wide">
            <span class="label">收货地址</span><span>{{ order.receiverAddress }}</span>
          </div>
          <div class="info-item wide" v-if="order.remark">
            <span class="label">订单备注</span><span>{{ order.remark }}</span>
          </div>
        </div>
        <div class="amount-panel">
          <div class="amount-row">
            <span>商品总额</span><span>¥{{ format(order.totalAmount) }}</span>
          </div>
          <!-- 会员优惠已含在成交单价里，只做说明，不参与减法 -->
          <div v-if="Number(order.memberDiscount) > 0" class="amount-row member-included">
            <span>会员优惠（已含在商品价内）</span><span>¥{{ format(order.memberDiscount) }}</span>
          </div>
          <!-- 券/积分才是真正从商品总额里扣减的项，保证 商品总额 − 券 − 积分 + 运费 = 实付 -->
          <div v-if="Number(order.couponDiscount) > 0" class="amount-row discount">
            <span>优惠券</span><span class="discount-val">-¥{{ format(order.couponDiscount) }}</span>
          </div>
          <div v-if="Number(order.pointsDiscount) > 0" class="amount-row discount">
            <span>积分抵扣（{{ order.pointsUsed }} 积分）</span
            ><span class="discount-val">-¥{{ format(order.pointsDiscount) }}</span>
          </div>
          <div class="amount-row">
            <span>运费</span><span>¥{{ format(order.freightAmount) }}</span>
          </div>
          <div class="amount-row total">
            <span>实付款</span><span class="total-price">¥{{ format(order.payAmount) }}</span>
          </div>
        </div>
      </el-card>
    </template>

    <PaymentDialog v-model="payDialogVisible" :order="payTarget" @paid="onPaid" />

    <!-- 评价弹窗 -->
    <ReviewDialog v-model="reviewDialogVisible" :order-item="reviewingItem" @submitted="onReviewSubmitted" />
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Clock, Van, Select, SuccessFilled, Location, Timer, Plus, Guide } from '@element-plus/icons-vue'
import { orderDetail, orderReceive, orderRefundApply, orderCancel, orderGroupCancel } from '@/api/order'
import { orderGroupDetail } from '@/api/order'
import { orderTraces } from '@/api/order'
import { orderColdChain } from '@/api/order'
import { orderStorageAdvice, orderStorageReminder } from '@/api/order'
import { orderRefundProgress, orderDispatchMap } from '@/api/order'
import { recipeRecommend } from '@/api/recipe'
import { cartAdd } from '@/api/cart'
import { invoiceApply, invoiceOfOrder } from '@/api/invoice'
import { reviewByOrderItem } from '@/api/review'
import { uploadEvidence, aftersaleApply, aftersaleMy } from '@/api/aftersale'
import { platformTicketCreate, platformMyTickets } from '@/api/platform'
import { maskPhone } from '@/utils/phone'
import { formatTime } from '@/utils/formatTime'
import { ORDER_STATUS, label } from '@/utils/labels'
import { humanError } from '@/utils/error'
import PaymentDialog from '@/components/PaymentDialog.vue'
import ReviewDialog from '@/components/ReviewDialog.vue'
import LazyImg from '@/components/LazyImg.vue'
import DeliveryTrackMap from '@/components/DeliveryTrackMap.vue'
import { STATUS } from '@/utils/brandPalette'

const route = useRoute()
const router = useRouter()

const order = ref(null)
const loading = ref(true)
const payDialogVisible = ref(false)

/** 组账单信息（跨店合单时才有；单店铺或老后端降级时为 null） */
const groupInfo = ref(null)

/** 支付对象：多店铺合单时把组信息交给支付弹窗，让它走「一笔支付覆盖整组」 */
const payTarget = computed(() => {
  const g = groupInfo.value
  if (g && Number(g.merchantCount) > 1 && order.value?.status === 'CREATED') {
    return {
      groupNo: g.groupNo,
      merchantCount: g.merchantCount,
      id: order.value.id,
      orderNo: order.value.orderNo,
      payAmount: g.payAmount,
      remainSeconds: g.remainSeconds
    }
  }
  return order.value
})

// 物流轨迹
const traces = ref([])

// 冷链在途温度记录（订单/运单绑定）
const coldChainRecords = ref([])
// 追溯表折叠：默认只展示最新若干条，超过则提供展开/收起
const COLD_FOLD = 6
const coldExpanded = ref(false)
const coldTableData = computed(() =>
  coldExpanded.value ? coldChainRecords.value : coldChainRecords.value.slice(0, COLD_FOLD)
)

// 保鲜与食用建议（只读，订单本人）
const storageAdvice = ref(null)

// 退款进度时间线（只读，订单本人）
const refundProgress = ref(null)

// 配送地图数据（门店/收货地址/骑手坐标；缺坐标时地图组件回退矢量轨迹）
const dispatchInfo = ref(null)

// 菜谱灵感（按本单食材匹配）
const recipeData = ref(null)

// ==================== 配送进度可视化地图（纯矢量轨迹，无第三方瓦片） ====================
/** 从收货地址中取城市（如「四川省成都市武侯区…」→「成都市」；兼容直辖市/无省前缀） */
const destCity = computed(() => {
  const addr = (order.value?.receiverAddress || '').replace(/^.*?(省|自治区)/, '')
  const m = addr.match(/^([\u4e00-\u9fa5]{2,8}?市)/)
  return m ? m[1] : '收货地'
})
const originLabel = computed(() => '发货门店')

/** 进度：已送达=100%；运输中按「发货→预计送达」时间比例估算；待支付/已取消=0%（车停在起点） */
const trackProgress = computed(() => {
  const o = order.value
  if (!o) return 0
  if (['DELIVERED', 'COMPLETED'].includes(o.status)) return 1
  if (['CREATED', 'CANCELLED'].includes(o.status)) return 0
  // 备货中车还停在门店：进度给 0，别让轨迹看起来已经出发
  if (o.status === 'PAID') return 0
  if (o.shipTime && o.expectedArrivalTime) {
    const s = new Date(String(o.shipTime).replace(' ', 'T')).getTime()
    const e = new Date(String(o.expectedArrivalTime).replace(' ', 'T')).getTime()
    if (e > s) return Math.min(0.97, Math.max(0.18, (Date.now() - s) / (e - s)))
  }
  return 0.55
})

const trackHead = computed(() => {
  const o = order.value
  if (!o) return '配送中'
  if (['DELIVERED', 'COMPLETED'].includes(o.status)) return `已送达${destCity.value}`
  if (o.status === 'SHIPPED') return `正在发往${destCity.value}`
  if (o.status === 'PAID') return '商家备货中'
  if (o.status === 'CANCELLED') return '订单已取消'
  return '等待支付'
})

/** 只有发货后骑手才算上路（dispatch-map 也按这个口径下发骑手位置） */
const riderOnWay = computed(() => ['SHIPPED', 'DELIVERED', 'COMPLETED'].includes(order.value?.status || ''))

// ==================== 联系配送骑手（平台隐私保护号，可直接拨打） ====================
/** 订单 VO 下发的完整可拨打号码；历史掩码数据与平台单都由后端还原，前端不再自己 mask */
const riderPhone = computed(() => order.value?.riderPhone || '')
const riderContactVisible = ref(false)

function openRiderContact() {
  if (!riderPhone.value) {
    ElMessage.info('本单暂未分配可联系的骑手，可联系平台客服协助')
    return
  }
  riderContactVisible.value = true
}

async function copyRiderPhone() {
  const p = riderPhone.value
  if (!p) return
  try {
    await navigator.clipboard.writeText(p)
    ElMessage.success('骑手联系号码已复制')
  } catch (e) {
    ElMessage.info(`请手动复制：${p}`)
  }
}

const etaCaption = computed(() =>
  order.value && ['DELIVERED', 'COMPLETED'].includes(order.value.status) ? '签收时间' : '预计送达'
)

const trackEta = computed(() => {
  const o = order.value
  if (!o) return '--'
  if (['DELIVERED', 'COMPLETED'].includes(o.status)) {
    return o.receiveTime ? formatArrival(o.receiveTime) : '已签收'
  }
  // 预计送达已过期（如演示数据）：运输中显示「即将送达」，避免出现过去的时间
  if (o.expectedArrivalTime) {
    const eta = new Date(String(o.expectedArrivalTime).replace(' ', 'T')).getTime()
    if (eta > Date.now()) return formatArrival(o.expectedArrivalTime)
    return o.status === 'SHIPPED' ? '即将送达' : formatArrival(o.expectedArrivalTime)
  }
  if (o.etaMinutes != null) return `约 ${o.etaMinutes} 分钟`
  return '--'
})

async function copyOrderNo() {
  try {
    await navigator.clipboard.writeText(order.value.orderNo)
    ElMessage.success('订单号已复制')
  } catch (e) {
    ElMessage.info(order.value.orderNo)
  }
}

/** 组账单信息：仅当本单属于多店铺合单时才展示分组区域；取不到就降级为普通单订单详情 */
async function loadGroupInfo() {
  groupInfo.value = null
  const groupNo = order.value?.groupNo
  if (!groupNo) return
  try {
    const res = await orderGroupDetail(groupNo)
    groupInfo.value = res.data || null
  } catch (e) {
    groupInfo.value = null
  }
}

function openGroupOrder(sub) {
  if (!sub || !sub.orderNo || sub.orderNo === order.value?.orderNo) return
  router.push(`/order/${sub.orderNo}`)
}

async function loadTraces() {
  if (!order.value) return
  try {
    const res = await orderTraces(order.value.orderNo)
    traces.value = res.data || []
  } catch (e) {
    traces.value = []
  }
}

async function loadColdChain() {
  if (!order.value || order.value.deliveryType !== 'COLD_CHAIN') {
    coldChainRecords.value = []
    return
  }
  try {
    const res = await orderColdChain(order.value.orderNo)
    coldChainRecords.value = res.data || []
  } catch (e) {
    coldChainRecords.value = []
  }
}
async function loadStorageAdvice() {
  if (!order.value || order.value.status === 'CANCELLED') {
    storageAdvice.value = null
    return
  }
  try {
    const res = await orderStorageAdvice(order.value.orderNo)
    storageAdvice.value = res.data || null
  } catch (e) {
    storageAdvice.value = null
  }
}
async function loadDispatchMap() {
  if (!order.value) return
  try {
    const res = await orderDispatchMap(order.value.orderNo)
    dispatchInfo.value = res.data || null
  } catch (e) {
    dispatchInfo.value = null
  }
}
async function loadRefundProgress() {
  if (!order.value) return
  try {
    const res = await orderRefundProgress(order.value.orderNo)
    refundProgress.value = res.data || null
  } catch (e) {
    refundProgress.value = null
  }
}
async function loadRecipes() {
  if (!order.value || order.value.status === 'CANCELLED' || !order.value.items?.length) {
    recipeData.value = null
    return
  }
  try {
    const res = await recipeRecommend({ orderNo: order.value.orderNo, limit: 3 })
    recipeData.value = res.data || null
  } catch (e) {
    recipeData.value = null
  }
}
const reminding = ref(false)
async function sendStorageReminder() {
  if (!order.value) return
  reminding.value = true
  try {
    const res = await orderStorageReminder(order.value.orderNo)
    const d = res.data || {}
    ElMessage.success(d.created ? '已发送保鲜提醒，可在右上角站内信查看' : '已提醒过啦，可在站内信查看')
  } catch (e) {
    // 请求层已提示
  } finally {
    reminding.value = false
  }
}
async function addMissingIngredient(m) {
  try {
    await cartAdd({ productId: m.productId, quantity: 1 })
    ElMessage.success(`已加购：${m.name}`)
  } catch (e) {
    // 错误已由请求层提示
  }
}

function productName(pid) {
  const item = (order.value?.items || []).find((i) => i.productId === pid)
  return item?.productName || `商品 #${pid}`
}

function zoneText(zone) {
  return { COLD: '冷藏 0~4℃', FROZEN: '冷冻 ≤-18℃', NORMAL: '常温', AMBIENT: '常温' }[zone] || zone
}

function sourceText(source) {
  return {
    IOT_MOCK: '探针', MQTT: 'IoT 网关', MANUAL: '人工',
    REPORT: '设备上报', TRACE: '轨迹节点'
  }[source] || source
}

function formatTraceTime(t) {
  return t ? String(t).replace('T', ' ').substring(0, 19) : ''
}

// 评价
const reviewDialogVisible = ref(false)
const reviewingItem = ref(null)
const reviewedItemIds = ref(new Set())

// 已收货/已完成订单才可评价
const canReview = computed(
  () => order.value && (order.value.status === 'DELIVERED' || order.value.status === 'COMPLETED')
)

const stepActive = computed(() => {
  const map = { CREATED: 0, PAID: 1, SHIPPED: 2, DELIVERED: 3, COMPLETED: 4, CANCELLED: 0 }
  return map[order.value?.status] ?? 0
})

const statusIcon = computed(() => {
  const map = {
    CREATED: Clock,
    PAID: Van,
    SHIPPED: Van,
    DELIVERED: Select,
    COMPLETED: SuccessFilled,
    CANCELLED: Clock
  }
  return map[order.value?.status] || Clock
})

const statusColor = computed(() => {
  const map = {
    CREATED: STATUS.warning,
    PAID: STATUS.success,
    SHIPPED: STATUS.success,
    DELIVERED: STATUS.success,
    COMPLETED: STATUS.success,
    CANCELLED: STATUS.info
  }
  return map[order.value?.status] || STATUS.info
})

function onPay() {
  payDialogVisible.value = true
}

async function onPaid() {
  payDialogVisible.value = false
  ElMessage.success('支付成功')
  await load()
}

async function onReceive() {
  await ElMessageBox.confirm('确认已收到商品？', '确认收货', { type: 'warning' })
  await orderReceive(order.value.orderNo)
  ElMessage.success('已确认收货')
  await load()
}

/** P1-3：已支付未发货订单自主取消——确认后原路退款 */
async function onCancelUnshipped() {
  await ElMessageBox.confirm(
    `订单 ${order.value.orderNo} 已支付但尚未发货，确认取消？款项将原路退回。`,
    '取消并退款',
    { type: 'warning' }
  )
  await orderCancel(order.value.orderNo, '用户取消')
  ElMessage.success('订单已取消，款项原路退回中')
  await load()
}

/** 取消整单：组内所有店铺子单一次性取消，库存/券/积分一并回补，组置 CLOSED */
async function onCancelGroup() {
  const count = groupInfo.value?.orders?.length || groupInfo.value?.merchantCount || 0
  await ElMessageBox.confirm(
    `确认取消这笔合单？将同时取消 ${count} 家店铺的待支付订单，优惠券与积分会退回。`,
    '取消整单',
    { type: 'warning', confirmButtonText: '取消整单', cancelButtonText: '再想想' }
  )
  // 重复取消仍返回 200，但 alreadyClosed=true：明确提示「该账单已取消」，不再静默成功
  const res = await orderGroupCancel(groupInfo.value.groupNo, '用户取消合单')
  if (res?.data?.alreadyClosed) {
    ElMessage.warning(res.data.message || '该账单已取消，无需重复操作')
  } else {
    ElMessage.success(res?.data?.message || '整单已取消，库存与优惠已退回')
  }
  await load()
}

/**
 * 可申请退款：已支付未完结，或已完成但在售后窗口内（默认 7 天，自收货时间起，与后端
 * refund.after-sale-days 对齐；后端为权威校验，此处仅控制按钮显隐），
 * 且无进行中的退款申请（被驳回后可再次申请）。
 */
const AFTER_SALE_DAYS = 7
const canRefund = computed(() => {
  const o = order.value
  if (!o) return false
  const rs = o.refundStatus || 'NONE'
  if (rs !== 'NONE' && rs !== 'REJECTED') return false
  if (['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)) return true
  // 已完成订单：仅售后窗口内可申请（兜底 receiveTime 缺失时不允许，交后端裁决）
  if (o.status === 'COMPLETED' && o.receiveTime) {
    const received = new Date(o.receiveTime.replace(' ', 'T'))
    const deadline = Date.now() - AFTER_SALE_DAYS * 24 * 3600 * 1000
    return received.getTime() >= deadline
  }
  return false
})

const qualitySubmitting = ref(false)
/** 运输途中冷链超温：一键申请品质赔付（复用整单退款通道，reason 标记温控） */
async function onQualityCompensation() {
  qualitySubmitting.value = true
  try {
    const reason = `冷链运输超温品质保障赔付（订单 ${order.value.orderNo}，运输途中温度异常）`
    await orderRefundApply(order.value.orderNo, reason)
    ElMessage.success('品质赔付申请已提交，平台将优先审核')
    await load()
  } catch (e) {
    ElMessage.error(humanError(e, '申请失败，请稍后重试'))
  } finally {
    qualitySubmitting.value = false
  }
}

async function onRefundApply() {
  const { value } = await ElMessageBox.prompt('请填写退款原因，商家将尽快审核', '申请退款', {
    confirmButtonText: '提交申请',
    cancelButtonText: '取消',
    inputPattern: /.+/,
    inputErrorMessage: '退款原因不能为空',
    inputPlaceholder: '如：商品不新鲜 / 送错了 / 不想要了'
  }).catch(() => ({ value: null }))
  if (!value) return
  await orderRefundApply(order.value.orderNo, value)
  ElMessage.success('退款申请已提交，等待商家审核')
  await load()
}

// ==================== P3-1 部分退款 ====================
const partialVisible = ref(false)
const partialReason = ref('')
const partialSubmitting = ref(false)
const refundQty = ref({})

function openPartial() {
  const map = {}
  for (const it of order.value.items || []) {
    map[it.id] = 0
  }
  refundQty.value = map
  partialReason.value = ''
  partialVisible.value = true
}

/** 按实付比例粗估（与后端同口径，但已退部分按整单商品额近似，仅作提示，最终由后端计算） */
const partialEstimate = computed(() => {
  const o = order.value
  if (!o) return '0.00'
  const items = o.items || []
  const goodsTotal = items.reduce((s, it) => s + Number(it.price) * Number(it.quantity), 0)
  const picked = items.reduce(
    (s, it) => s + Number(it.price) * Number(refundQty.value[it.id] || 0),
    0
  )
  if (goodsTotal <= 0 || picked <= 0) return '0.00'
  const remainPay = Math.max(0, Number(o.payAmount || 0) - Number(o.partialRefundAmount || 0))
  return Math.min(remainPay, (picked * remainPay) / goodsTotal).toFixed(2)
})

async function submitPartial() {
  const lines = Object.entries(refundQty.value)
    .filter(([, q]) => Number(q) > 0)
    .map(([id, q]) => ({ orderItemId: Number(id), quantity: Number(q) }))
  if (!lines.length) {
    ElMessage.warning('请选择要退款的商品件数')
    return
  }
  if (!partialReason.value.trim()) {
    ElMessage.warning('请填写退款原因')
    return
  }
  partialSubmitting.value = true
  try {
    await orderRefundApply(order.value.orderNo, partialReason.value.trim(), lines)
    ElMessage.success('部分退款申请已提交，等待商家审核')
    partialVisible.value = false
    await load()
  } finally {
    partialSubmitting.value = false
  }
}

// ==================== P3-3 电子发票 ====================
const invoiceVisible = ref(false)
const invoice = ref(null)
const invoiceSubmitting = ref(false)
const invoiceForm = ref({ type: 'PERSONAL', title: '', taxNo: '', content: '生鲜商品' })

const invoiceAmount = computed(() => {
  const o = order.value
  if (!o) return 0
  // 优先用服务端核算结果（实付 − 累计退款 − 赔付），保证预览与实际开票额一致；
  // 演示镜像未返回该字段时按同口径本地推算（赔付计入 compensateAmount）
  if (o.invoiceableAmount != null) return Math.max(0, Number(o.invoiceableAmount))
  const refunded = Number(o.partialRefundAmount || 0) + Number(o.compensateAmount || 0)
  return Math.max(0, Number(o.payAmount || 0) - refunded)
})

const canInvoice = computed(() => {
  const o = order.value
  if (!o) return false
  return ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status) && invoiceAmount.value > 0
})

function invoiceStatusText(inv) {
  if (!inv) return ''
  // 未生成发票号就作废的，是「申请被驳回」；已开票后作废才是红冲
  if (inv.status === 'CANCELLED') return inv.invoiceNo ? '已红冲' : '已驳回'
  return { APPLIED: '待开票', ISSUED: '已开票' }[inv.status] || inv.status
}

async function openInvoice() {
  invoiceVisible.value = true
  try {
    const res = await invoiceOfOrder(order.value.orderNo)
    invoice.value = res.data || null
    if (!invoice.value && !invoiceForm.value.title) {
      invoiceForm.value.title = order.value.receiverName || ''
    }
  } catch (e) {
    invoice.value = null
  }
}

async function submitInvoice() {
  if (!String(invoiceForm.value.title || '').trim()) {
    ElMessage.warning('请填写发票抬头')
    return
  }
  if (invoiceForm.value.type === 'COMPANY' && !String(invoiceForm.value.taxNo || '').trim()) {
    ElMessage.warning('企业抬头请填写纳税人识别号')
    return
  }
  invoiceSubmitting.value = true
  try {
    await invoiceApply({ orderNo: order.value.orderNo, ...invoiceForm.value })
    ElMessage.success('开票申请已提交')
    await openInvoice()
  } finally {
    invoiceSubmitting.value = false
  }
}

// ==================== D1 售后工单（结构化举证 + 小额极速赔） ====================
const afterSaleVisible = ref(false)
const afterSaleSubmitting = ref(false)
const afterSaleFiles = ref([])
const afterSaleTickets = ref([])
/** 售后类型：缺重核验基于收货后的实测实重，未发货订单不提供该选项（后端为权威校验） */
const afterSaleTypes = computed(() => {
  const all = [
    { value: 'QUALITY', label: '商品变质' },
    { value: 'WEIGHT', label: '缺重少称' },
    { value: 'DAMAGE', label: '包装破损' },
    { value: 'WRONG', label: '发错商品' },
    { value: 'OTHER', label: '其他问题' }
  ]
  const st = order.value?.status
  if (!['SHIPPED', 'DELIVERED', 'COMPLETED'].includes(st)) {
    return all.filter((t) => t.value !== 'WEIGHT')
  }
  return all
})
const afterSaleForm = ref({ orderItemId: null, quantity: 1, type: 'QUALITY', reason: '', actualWeight: null })

// ==================== 平台介入（联系平台 / 严重超时 / 退款被拒 / 售后被拒） ====================
const platformTickets = ref([])
const escalateVisible = ref(false)
const escalateSubmitting = ref(false)
const escalateForm = ref({ type: 'OTHER', reason: '', contactPhone: '' })

const platformActive = computed(() => platformTickets.value.find((t) => t.active) || null)
const paidOrder = computed(() => ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(order.value?.status))

/** 当前超时分钟数：在途按当前时间算，已送达按签收时间算（与后端核算口径一致） */
const delayMinutesNow = computed(() => {
  const o = order.value
  if (!o || !o.expectedArrivalTime) return 0
  const eta = new Date(String(o.expectedArrivalTime).replace(' ', 'T')).getTime()
  const end =
    ['DELIVERED', 'COMPLETED'].includes(o.status) && o.receiveTime
      ? new Date(String(o.receiveTime).replace(' ', 'T')).getTime()
      : Date.now()
  return Math.max(0, Math.round((end - eta) / 60000))
})
const severeDelay = computed(() => paidOrder.value && delayMinutesNow.value >= 60)
const rejectedAfterSale = computed(
  () => afterSaleTickets.value.find((t) => t.status === 'REJECTED') || null
)
const canEscalate = computed(() => paidOrder.value)

const escalateTypes = computed(() => {
  const list = []
  if (severeDelay.value) {
    list.push({ value: 'DELAY', label: `配送严重超时（已超 ${delayMinutesNow.value} 分钟）` })
  }
  if (order.value?.refundStatus === 'REJECTED') {
    list.push({ value: 'REFUND_REJECTED', label: '商家拒绝退款' })
  }
  if (rejectedAfterSale.value) {
    list.push({ value: 'AFTERSALE_REJECTED', label: '售后被商家拒绝' })
  }
  list.push({ value: 'OTHER', label: '其他问题' })
  return list
})
const defaultEscalateType = computed(() => escalateTypes.value[0]?.value || 'OTHER')

/** 平台核算口径的前端预估，仅用于让用户知道大概能退多少，最终由平台核实 */
const escalateEstimate = computed(() => {
  const o = order.value
  if (!o) return 0
  if (escalateForm.value.type === 'DELAY') return Math.max(Number(o.freightAmount) || 0, 5)
  if (escalateForm.value.type === 'REFUND_REJECTED') return Number(o.refundAmount) || 0
  if (escalateForm.value.type === 'AFTERSALE_REJECTED') {
    const t = rejectedAfterSale.value
    return Number(t?.refundDiff ?? t?.applyAmount ?? 0) || 0
  }
  return 0
})

function prefillEscalateReason(type) {
  if (type === 'DELAY') {
    return `订单已超过承诺送达时间 ${delayMinutesNow.value} 分钟，商家尚未给出处理方案，请平台协助核实。`
  }
  if (type === 'REFUND_REJECTED') {
    return `商家驳回退款申请，驳回原因：${order.value?.refundAuditRemark || '未说明'}。请平台核实订单情况。`
  }
  if (type === 'AFTERSALE_REJECTED' && rejectedAfterSale.value) {
    return `售后工单 ${rejectedAfterSale.value.ticketNo} 被商家拒绝，请平台核实处理。`
  }
  return ''
}

function openEscalate(type) {
  const t = type || defaultEscalateType.value
  escalateForm.value = {
    type: t,
    reason: prefillEscalateReason(t),
    contactPhone: order.value?.receiverPhone || ''
  }
  escalateVisible.value = true
}

async function submitEscalate() {
  const f = escalateForm.value
  if (!f.reason || f.reason.trim().length < 10) {
    ElMessage.warning('问题描述需 10 字以上，请补充现场细节')
    return
  }
  escalateSubmitting.value = true
  try {
    await platformTicketCreate({
      orderNo: order.value.orderNo,
      type: f.type,
      reason: f.reason.trim(),
      contactPhone: f.contactPhone || undefined
    })
    ElMessage.success('平台已受理，将在 24 小时内核实处理')
    escalateVisible.value = false
    await loadPlatformTickets()
  } catch (e) {
    /* 响应拦截器已提示错误 */
  } finally {
    escalateSubmitting.value = false
  }
}

async function loadPlatformTickets() {
  if (!order.value) return
  try {
    const res = await platformMyTickets({ orderNo: order.value.orderNo })
    platformTickets.value = res.data || []
  } catch (e) {
    platformTickets.value = []
  }
}

/** 可申请售后：仅已发货/已收货的商品争议（未发货退款走「取消并退款」整单通道），后端为权威校验 */
const canAfterSale = computed(() => {
  const o = order.value
  if (!o) return false
  const rs = o.refundStatus || 'NONE'
  if (rs === 'APPLIED' || rs === 'APPROVED') return false
  if (['SHIPPED', 'DELIVERED'].includes(o.status)) return true
  if (o.status === 'COMPLETED' && o.receiveTime) {
    const received = new Date(o.receiveTime.replace(' ', 'T'))
    return received.getTime() >= Date.now() - AFTER_SALE_DAYS * 24 * 3600 * 1000
  }
  return false
})

const maxAfterSaleQty = computed(() => {
  const it = order.value?.items?.find((i) => i.id === afterSaleForm.value.orderItemId)
  return it ? it.quantity : 1
})

function openAfterSale() {
  afterSaleForm.value = {
    orderItemId: order.value.items?.[0]?.id ?? null,
    quantity: 1,
    type: 'QUALITY',
    reason: '',
    actualWeight: null
  }
  afterSaleFiles.value = []
  afterSaleVisible.value = true
}

async function onEvidenceUpload(options) {
  try {
    const url = await uploadEvidence(options.file)
    options.onSuccess(url)
    afterSaleFiles.value.push({ name: options.file.name, url, uid: `ev_${Date.now()}_${Math.random()}` })
  } catch (e) {
    options.onError(e)
  }
}

function onEvidenceRemove(file) {
  afterSaleFiles.value = afterSaleFiles.value.filter((f) => f.uid !== file.uid)
}

function onEvidenceExceed() {
  ElMessage.warning('最多上传 6 张凭证图片')
}

async function submitAfterSale() {
  const f = afterSaleForm.value
  if (!f.reason || f.reason.trim().length < 10) {
    ElMessage.warning('问题描述需 10 字以上，请补充现场细节')
    return
  }
  // D2：缺重工单须填写实测实重（后端据此与标重/允许偏差比对核算补差）
  if (f.type === 'WEIGHT' && (!f.actualWeight || f.actualWeight <= 0)) {
    ElMessage.warning('请填写实测实重（克），系统将按缺重比例自动核算补差')
    return
  }
  afterSaleSubmitting.value = true
  try {
    const res = await aftersaleApply({
      orderNo: order.value.orderNo,
      orderItemId: f.orderItemId || undefined,
      quantity: f.orderItemId ? f.quantity : 1,
      type: f.type,
      reason: f.reason.trim(),
      evidenceUrls: afterSaleFiles.value.map((x) => x.url),
      actualWeight: f.type === 'WEIGHT' ? f.actualWeight : undefined
    })
    ElMessage.success(
      res.data?.status === 'REFUNDED'
        ? res.data?.refundDiff != null
          ? `缺重补差已通过，¥${format(res.data.refundDiff)} 原路退回中`
          : '极速赔已通过，退款原路退回中'
        : res.data?.status === 'CLOSED'
          ? '实重在允许偏差范围内，无需补差'
          : '售后工单已提交，商家将尽快处理'
    )
    afterSaleVisible.value = false
    await loadAfterSaleTickets()
  } catch (e) {
    /* 响应拦截器已提示错误 */
  } finally {
    afterSaleSubmitting.value = false
  }
}

async function loadAfterSaleTickets() {
  if (!order.value) return
  try {
    const res = await aftersaleMy()
    afterSaleTickets.value = (res.data || []).filter((t) => t.orderNo === order.value.orderNo)
  } catch (e) {
    afterSaleTickets.value = []
  }
}

// 合单子订单切换走 /order/:orderNo 同路由，组件不会重建：按 orderNo 重新加载。
// 用自增序号丢弃切换前尚未返回的旧订单响应，避免旧数据覆盖新订单（等同终止旧轮询的效果）。
let loadSeq = 0
async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await orderDetail(route.params.orderNo)
    if (seq !== loadSeq) return
    order.value = res.data
    await loadGroupInfo()
    await loadTraces()
    await loadColdChain()
    await loadStorageAdvice()
    await loadDispatchMap()
    await loadRefundProgress()
    await loadRecipes()
    await loadAfterSaleTickets()
    await loadPlatformTickets()
    // 已评价状态批量探测（可评价订单才有意义）
    reviewedItemIds.value = new Set()
    if (canReview.value && order.value.items) {
      await Promise.all(
        order.value.items.map(async (item) => {
          try {
            const rv = await reviewByOrderItem(item.id)
            if (rv.data) {
              reviewedItemIds.value.add(item.id)
            }
          } catch (e) {
            // 单个探测失败不影响其他
          }
        })
      )
    }
  } catch (e) {
    if (seq !== loadSeq) return
    // 订单不存在 / 不属于当前账号：归属校验的预期结果，安静退回「我的订单」即可，
    // 新号看到的是正常的空列表，不会冒出「订单不存在」这类内部错误弹窗。
    // 网络中断、服务不可用等真实故障不属于归属问题，仍需给一次可读反馈。
    if (!e?.business) {
      ElMessage.error(humanError(e, '订单加载失败，请稍后重试'))
    }
    router.replace('/orders')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function onOpenReview(item) {
  reviewingItem.value = item
  reviewDialogVisible.value = true
}

function onReviewSubmitted(orderItemId) {
  reviewedItemIds.value.add(orderItemId)
  ElMessage.success('评价发布成功')
}

function imgClass(item) {
  return {
    'img-fresh': item.freshnessLevel === 'FRESH',
    'img-cold': item.freshnessLevel === 'COLD',
    'img-frozen': item.freshnessLevel === 'FROZEN'
  }
}
function freshnessText(level) {
  return { FRESH: '生鲜', COLD: '冰鲜', FROZEN: '冷冻' }[level] || '生鲜'
}
function freshnessType(level) {
  return { FRESH: 'success', COLD: 'primary', FROZEN: 'info' }[level] || 'success'
}
function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

/** 行级优惠来源文案（与后端 OrderItemPromoVO.promoType 对齐） */
const PROMO_TYPE_LABEL = {
  MEMBER: '会员价优惠',
  COUPON: '优惠券',
  SECKILL: '秒杀优惠',
  NEAR_EXPIRY: '临期折扣'
}

/**
 * 订单行的逐项优惠明细：优先用后端返回的 promoDetails（含来源单据），
 * 老数据没有明细时退回 discountAmount + promoType 的单条摘要。
 * 这里的金额均「已含在成交单价内」，只作说明，不参与页面减法。
 */
function promoLinesOf(item) {
  if (!item) return []
  const details = Array.isArray(item.promoDetails) ? item.promoDetails : []
  if (details.length) {
    return details
      .map((d, i) => ({
        promoType: d.promoType,
        promoRefId: d.promoRefId,
        amount: Number(d.discountAmount || 0),
        sortNo: d.sortNo == null ? i : Number(d.sortNo),
        label: PROMO_TYPE_LABEL[d.promoType] || '优惠'
      }))
      .filter((p) => p.amount > 0)
      .sort((a, b) => a.sortNo - b.sortNo)
  }
  const total = Number(item.discountAmount || 0)
  if (total <= 0) return []
  return [
    {
      promoType: item.promoType || 'NONE',
      promoRefId: item.promoRefId,
      amount: total,
      sortNo: 0,
      label: PROMO_TYPE_LABEL[item.promoType] || '优惠'
    }
  ]
}

/** 预计送达时间格式化：2026-10-15T21:30:00 → 今天 21:30 / 10月16日 21:30 */
function formatArrival(t) {
  if (!t) return '--'
  const d = new Date(String(t).replace(' ', 'T'))
  const pad = (n) => String(n).padStart(2, '0')
  const hm = `${pad(d.getHours())}:${pad(d.getMinutes())}`
  const now = new Date()
  const sameDay = d.toDateString() === now.toDateString()
  return sameDay ? `今天 ${hm}` : `${d.getMonth() + 1}月${d.getDate()}日 ${hm}`
}

/** 驳回通知/售后被拒通知直达：?escalate=1 打开「联系平台」并预选最匹配的类型 */
function consumeEscalateQuery() {
  if (String(route.query.escalate) !== '1' || !order.value) return
  openEscalate()
  const query = { ...route.query }
  delete query.escalate
  router.replace({ query })
}

// 同路由切换子订单（合单）不会重新挂载，按 orderNo 变化重新加载；
// immediate 覆盖首次进入，替代原 onMounted 的一次性加载。
watch(
  () => route.params.orderNo,
  async () => {
    await load()
    consumeEscalateQuery()
  },
  { immediate: true }
)

// 已停留在本订单页时再点驳回通知：只变 query 不会重新挂载，需按参数变化再触发
watch(
  () => route.query.escalate,
  () => consumeEscalateQuery()
)
</script>

<style scoped>
.breadcrumb {
  margin-bottom: 16px;
}

.section {
  margin-bottom: 16px;
}

.status-panel {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.status-left {
  display: flex;
  align-items: center;
  gap: 14px;
}

.status-text {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text-1);
}

.status-sub {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin-top: 4px;
}

.sla-badge {
  margin-top: 8px;
  font-size: var(--fs-sm);
  font-weight: 600;
}
.sla-badge.sla-on_time {
  color: var(--brand-green);
}
.sla-badge.sla-late {
  color: var(--brand-price);
}
.sla-badge.sla-at_risk {
  color: var(--el-color-warning-dark-2);
}

.arrival-line {
  margin-top: 6px;
  font-size: var(--fs-sm);
  color: var(--brand-green);
}

.arrival-line b {
  font-weight: 700;
}

/* 退款状态条：与系统提示条一致的低调样式 */
.refund-line {
  margin-top: 6px;
  font-size: var(--fs-sm);
  color: var(--text-3);
  background: var(--bg-hover);
  border-radius: 6px;
  padding: 6px 10px;
}

.refund-line b {
  color: var(--text-1);
}

.cold-hold-alert {
  margin-bottom: 16px;
}

.cold-hold-body {
  font-size: var(--fs-sm);
  line-height: 1.7;
}

/* 平台介入 */
.platform-alert {
  margin-bottom: 16px;
}

.platform-alert-body {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
  font-size: var(--fs-sm);
  line-height: 1.7;
}

.platform-ticket-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 0;
  border-bottom: 0.5px solid var(--border-1);
}

.platform-ticket-row:last-child {
  border-bottom: none;
}

.pt-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.pt-type {
  font-size: var(--fs-sm);
  font-weight: 500;
}

.pt-no,
.pt-meta {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.pt-reason,
.pt-remark {
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 1.6;
}

.pt-remark {
  color: var(--brand-green);
}

.rider-contact-btn {
  margin-top: 8px;
}

.rc-rider {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.rc-avatar {
  width: 44px;
  height: 44px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--brand-green-tint);
  color: var(--brand-green);
}

.rc-name {
  font-size: var(--fs-lg, 16px);
  font-weight: 700;
  color: var(--text-1);
}

.rc-status {
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-top: 2px;
}

.rc-phone-label {
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-bottom: 4px;
}

.rc-phone {
  font-family: var(--font-mono, monospace);
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 1px;
  color: var(--brand-green);
  margin-bottom: 14px;
}

.rc-tip {
  margin-bottom: 10px;
}

.rc-fallback {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
}

.rc-call-link {
  margin-left: 8px;
  text-decoration: none;
}

.escalate-hotline {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 16px;
  margin-bottom: 14px;
  border-radius: var(--radius-md);
  background: var(--brand-green-tint);
}

.eh-label {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.eh-phone {
  font-size: var(--fs-xl);
  font-weight: 700;
  color: var(--brand-green);
  letter-spacing: 0.5px;
}

.eh-time {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
  text-align: right;
}

.escalate-order-no {
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-sm);
}

.escalate-estimate {
  font-size: var(--fs-md);
  font-weight: 700;
  color: #e6a23c;
}

.escalate-hint {
  margin-left: 8px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.escalate-tip {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
}

/* P3-1 部分退款弹窗 */
.refund-pick-list {
  margin: 14px 0;
  max-height: 240px;
  overflow-y: auto;
}

.refund-pick {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid var(--border-1);
}

.refund-pick-name {
  flex: 1;
  font-size: var(--fs-sm);
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.refund-pick-meta {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.refund-form {
  margin-top: 8px;
}

.refund-total {
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.refund-total b {
  color: var(--brand-price);
  font-size: var(--fs-lg);
}

.refund-hint {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

/* ===== D1 售后工单 ===== */
.evidence-tip {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.5;
}

.aftersale-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 0;
  border-bottom: 0.5px solid var(--border-1);
}

.aftersale-row:last-child {
  border-bottom: none;
}

.as-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.as-type {
  font-size: var(--fs-sm);
  font-weight: 500;
}

.as-product {
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.as-reason {
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 1.6;
}

.as-meta {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.as-remark {
  font-size: var(--fs-xs);
  color: var(--text-2);
  background: var(--bg-subtle);
  border-radius: 6px;
  padding: 6px 10px;
}

.as-evidence {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 2px;
}

.as-evidence-img {
  width: 64px;
  height: 64px;
  border-radius: 8px;
  border: 0.5px solid var(--border-1);
}

.pdf-badge {
  display: inline-block;
  padding: 0 6px;
  border-radius: var(--radius-xs);
  background: var(--brand-price);
  color: var(--text-invert);
  font-size: var(--fs-xs);
  font-weight: 700;
  line-height: 1.6;
}

.as-evidence-pdf {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-radius: 8px;
  border: 1px solid var(--border-1);
  color: var(--brand-green);
  font-size: var(--fs-sm);
  text-decoration: none;
  background: var(--bg-card);
}

.invoice-amount {
  font-weight: 500;
  color: var(--brand-price);
}

.storage-remind-btn {
  margin-left: auto;
}
.storage-summary {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-bottom: 10px;
  line-height: 1.6;
}
.storage-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px dashed var(--border-1);
  font-size: var(--fs-sm);
}
.storage-row:last-child {
  border-bottom: none;
}
.storage-order {
  flex-shrink: 0;
  font-weight: 600;
  color: var(--brand-price);
}
.storage-name {
  font-weight: 500;
  min-width: 140px;
}
.storage-life {
  color: var(--text-2);
  flex-shrink: 0;
}
.storage-tip {
  color: var(--text-2);
  flex: 1 1 240px;
}

.refund-meta {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-bottom: 10px;
}
.refund-timeline {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.refund-node {
  display: flex;
  gap: 10px;
  position: relative;
  padding-bottom: 14px;
}
.refund-node:not(:last-child)::before {
  content: '';
  position: absolute;
  left: 5px;
  top: 16px;
  bottom: 0;
  width: 1px;
  background: var(--border-1);
}
.refund-dot {
  flex-shrink: 0;
  width: 11px;
  height: 11px;
  border-radius: 50%;
  margin-top: 4px;
  background: var(--border-1);
}
.refund-node.is-done .refund-dot {
  background: var(--brand-accent);
}
.refund-node.is-pending .refund-dot {
  background: var(--amber-mid, #f0b429);
}
.refund-node.is-rejected .refund-dot {
  background: var(--brand-price);
}
.refund-title {
  font-size: var(--fs-sm);
  font-weight: 500;
}
.refund-time {
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-left: 8px;
  font-weight: 400;
}
.refund-detail {
  font-size: var(--fs-xs);
  color: var(--text-2);
  margin-top: 2px;
}

.recipe-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 14px;
}
.recipe-card {
  border: 1px solid var(--border-1);
  border-radius: var(--radius-md);
  padding: 12px 14px;
}
.recipe-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.recipe-emoji {
  font-size: 22px;
}
.recipe-name {
  font-size: var(--fs-md);
  font-weight: 600;
}
.recipe-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0;
}
.recipe-time {
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.recipe-line {
  font-size: var(--fs-xs);
  color: var(--text-2);
  margin-bottom: 6px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.chip {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--brand-green-tint);
  color: var(--text-1);
  font-size: var(--fs-xs);
}
.chip.missing {
  background: #fff7e8;
}
.chip.missing.buyable {
  cursor: pointer;
  color: var(--brand-price);
  border: 1px dashed var(--brand-price);
}
.recipe-steps {
  margin: 6px 0 0;
  padding-left: 18px;
  font-size: var(--fs-xs);
  color: var(--text-2);
  line-height: 1.7;
}

.goods-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--border-1);
}

.goods-row:last-child {
  border-bottom: none;
}

.goods-img {
  width: 56px;
  height: 56px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  flex-shrink: 0;
}

.goods-img .emoji {
  font-size: var(--fs-3xl);
}
.goods-img .prod-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  border-radius: inherit;
  display: block;
}

.img-fresh {
  background: linear-gradient(135deg, var(--tint-fresh-from), var(--tint-fresh-to));
}
.img-cold {
  background: linear-gradient(135deg, var(--teal-tint-bg), var(--teal-tint));
}
.img-frozen {
  background: linear-gradient(135deg, var(--tint-frozen-from), var(--tint-frozen-to));
}

.goods-info {
  flex: 1;
  min-width: 0;
}

.goods-name {
  font-size: var(--fs-base);
  color: var(--text-1);
  cursor: pointer;
}

.goods-name:hover {
  color: var(--el-color-primary);
}

.goods-spec {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}

/* 行级优惠明细：说明性文字，金额已含在成交价内，不使用减号与强调色 */
.goods-promo {
  margin-top: 4px;
  display: flex;
  flex-wrap: wrap;
  gap: 4px 10px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.goods-promo-label {
  color: var(--text-4);
}
.goods-promo-item {
  color: var(--brand-green-deep);
}

.goods-tags {
  margin-top: 4px;
}

.goods-price {
  width: 90px;
  text-align: right;
  color: var(--text-3);
  font-size: var(--fs-sm);
}

.goods-qty {
  width: 60px;
  text-align: center;
  color: var(--text-3);
  font-size: var(--fs-sm);
}

.goods-subtotal {
  width: 100px;
  text-align: right;
  color: var(--brand-price);
  font-weight: 600;
}

.goods-action {
  width: 80px;
  text-align: right;
}

.trace-header {
  display: flex;
  align-items: center;
  gap: 8px;
}

.cold-toggle-spacer {
  flex: 1;
}

.cold-more {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  margin-top: 10px;
}

.cold-more-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.trace-node {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text-1);
}
.trace-node.trace-warn {
  color: var(--el-color-danger);
}

.trace-desc {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-top: 2px;
}

.trace-meta {
  display: flex;
  gap: 16px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 4px;
}

.trace-temp {
  color: var(--teal-600);
}

/* 冷链温控追溯：温度值按是否超温着色 */
.temp-ok {
  color: var(--brand-green);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.temp-warn {
  color: var(--brand-price);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.num {
  font-variant-numeric: tabular-nums;
}
/* 配送进度 · 承运信息条 */
.courier-strip {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-sm);
  font-weight: 400;
  color: var(--text-3);
}
.courier-name {
  color: var(--text-2);
  font-weight: 600;
}
.courier-no {
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.3px;
}
.dispatch-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.dispatch-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 16px;
}
.dispatch-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background: var(--brand-green-tint);
}
.d-icon {
  color: var(--brand-green);
  flex-shrink: 0;
}
.d-value {
  font-size: var(--fs-xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.2;
}
.d-value small {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-4);
  margin-left: 2px;
}
.d-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}
.info-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 10px 16px;
  font-size: var(--fs-sm);
}

.info-item {
  display: flex;
  gap: 8px;
}

.info-item.wide {
  grid-column: span 2;
}

.label {
  color: var(--text-4);
  white-space: nowrap;
}

.amount-panel {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border-1);
}

.amount-row {
  display: flex;
  justify-content: flex-end;
  gap: 24px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 2;
}

.amount-row.total {
  font-size: var(--fs-base);
  color: var(--text-1);
}

/* 会员优惠已含在商品价内：只做说明，不参与减法 */
.amount-row.member-included {
  color: var(--text-3);
}
.amount-row.discount .discount-val {
  color: var(--brand-price);
  font-weight: 600;
}

.total-price {
  color: var(--brand-price);
  font-size: var(--fs-2xl);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* 立即支付：暖橙渐变强引导 */
.pay-btn {
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  border: none;
  color: var(--text-invert);
  font-weight: 600;
  padding: 0 20px;
  box-shadow: var(--shadow-accent);
  transition: all var(--transition-fast);
}
.pay-btn:hover {
  background: linear-gradient(120deg, var(--amber-mid), var(--orange-mid));
}

/* ==================== 跨店合单：合并账单卡片 ==================== */
.group-bill-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding-bottom: 10px;
  border-bottom: 1px dashed var(--border-2);
}

.group-bill-title {
  font-size: var(--fs-lg, 16px);
  font-weight: 700;
  color: var(--text-1);
}

.group-bill-no {
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.group-bill-count {
  margin-left: auto;
  font-size: var(--fs-xs);
  color: var(--brand-green);
}

.group-bill-total {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  padding: 12px 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.group-bill-pay {
  margin-left: auto;
  font-size: var(--fs-sm);
}
.group-bill-pay b {
  color: var(--brand-price);
  font-size: var(--fs-xl, 18px);
  font-variant-numeric: tabular-nums;
}

.group-bill-orders {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.group-bill-order {
  padding: 10px 12px;
  border: 1px solid var(--border-2);
  border-radius: 8px;
  cursor: pointer;
  transition: border-color var(--transition-fast, 0.2s), background var(--transition-fast, 0.2s);
}
.group-bill-order:hover {
  border-color: var(--brand-green);
  background: var(--bg-hover, #f7faf7);
}
.group-bill-order.current {
  border-color: var(--brand-green);
  background: var(--bg-hover, #f7faf7);
  cursor: default;
}

.gbo-main {
  display: flex;
  align-items: center;
  gap: 8px;
}

.gbo-shop {
  font-weight: 600;
  color: var(--text-1);
}

.gbo-sub {
  display: flex;
  gap: 16px;
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.group-bill-tip {
  margin-top: 12px;
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
}
</style>
