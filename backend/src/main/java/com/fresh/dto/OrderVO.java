package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单 VO（列表/详情共用，含明细）。
 */
@Data
public class OrderVO {

    private Long id;

    private String orderNo;

    /** 合单组号（单店铺时等于自身订单号） */
    private String groupNo;

    /** 所属店铺 id */
    private Long merchantId;

    /** 店铺名称（未查询时可为 null） */
    private String merchantName;

    private String status;

    private String statusText;

    /** 订单类型：NORMAL-普通 SECKILL-秒杀 PRESALE-预售 */
    private String orderType;

    private String orderTypeText;

    /** 预计发货时间（预售单） */
    private LocalDateTime expectedDeliveryTime;

    private String deliveryType;

    private String deliveryTypeText;

    /** 冷链运单号（冷链订单发货后生成） */
    private String waybillNo;

    /** 配送模式：STANDARD-标准配送 HALF_HOUR-半小时达 */
    private String deliveryMode;

    private String deliveryModeText;

    /** 半小时达不可达原因码（P0-2，降级为标准配送时给出） */
    private String deliveryReasonCode;

    /** 不可达原因文案 */
    private String deliveryReasonText;

    /** 履约模式（P0-1）：HOLD-平台持库 DROPSHIP-产地直发 */
    private String fulfillmentMode;

    /** 预计送达时间（半小时达订单） */
    private LocalDateTime expectedArrivalTime;

    /** 配送直线距离（km）：门店→收货地址（地理围栏/骑手调度，论文 4.4） */
    private BigDecimal deliveryDistanceKm;

    /** 预计送达时长（分钟）：简化 ETA（论文 4.4） */
    private Integer etaMinutes;

    /** 履约 SLA 状态：ON_TIME-准时 LATE-迟到 AT_RISK-在途超时 NORMAL-不适用 */
    private String slaStatus;

    /** 延迟分钟数（LATE / AT_RISK 时有值） */
    private Long delayMinutes;

    /** 已支付未发货的冷链单是否因温控异常暂缓发货 */
    private Boolean coldBlocked;

    /** 冷链配送期间是否出现过超温告警（前端显示「冷链异常」提示） */
    private Boolean coldAbnormal;

    /** 暂缓发货的温控证据（商品 / 实测温度 / 合规区间 / 采样时间） */
    private ColdChainIssueVO coldHold;

    /** 调度骑手名称（就近匹配） */
    private String riderName;

    /** 配送渠道快照：SELF-自有运力 PLATFORM-平台运力（NULL=历史单按 SELF） */
    private String deliveryChannel;

    /** 平台运单号（平台运力渠道） */
    private String platformShipNo;

    /** 平台骑手（姓名+电话快照） */
    private String platformRider;

    /** 站外投放渠道短码（NULL=自然流量或历史单） */
    private String trafficSource;

    /** 是否已开始拣货（存在「拣货中/已打包」轨迹） */
    private Boolean pickingStarted;

    /** 是否已完成拣货打包（存在「已打包」轨迹） */
    private Boolean packed;

    private BigDecimal totalAmount;

    private BigDecimal freightAmount;

    private BigDecimal payAmount;

    /** 使用的优惠券 id */
    private Long couponId;

    /** 优惠券抵扣金额 */
    private BigDecimal couponDiscount;

    /** 会员折扣抵扣金额 */
    private BigDecimal memberDiscount;

    /** 使用的积分数量 */
    private Integer pointsUsed;

    /** 积分抵扣金额 */
    private BigDecimal pointsDiscount;

    /** 总优惠金额 = 会员折扣 + 优惠券 + 积分抵扣 */
    private BigDecimal discountAmount;

    private String receiverName;

    private String receiverPhone;

    private String receiverAddress;

    /** 期望配送日期（用户选择的送达日） */
    private java.time.LocalDate deliveryDate;

    /** 期望配送时段（如 09:00-11:00） */
    private String deliverySlot;

    private String remark;

    private LocalDateTime payTime;

    private LocalDateTime shipTime;

    private LocalDateTime receiveTime;

    private LocalDateTime createdAt;

    /** 取消原因 */
    private String cancelReason;

    /** 退款状态：NONE-无退款 APPLIED-已申请 APPROVED-已同意(执行中) REJECTED-已驳回 REFUNDED-已退款 */
    private String refundStatus;

    /** 退款状态文案（前端直接展示） */
    private String refundStatusText;

    /** 退款单号 */
    private String refundNo;

    /** 退款原因（用户填写） */
    private String refundReason;

    /** 累计出金展示额 = 退款（含部分退款）+ 赔付，口径与统计侧 outflowOf 一致 */
    private BigDecimal refundAmount;

    /** 已部分退款累计额（P3-1；订单状态不变，仅金额累计） */
    private BigDecimal partialRefundAmount;

    /** 累计赔付额（COMP 独立支付单，排除 DUP 冲销） */
    private BigDecimal compensateAmount;

    /**
     * 当前可开票金额（只读派生值）= 实付 − 累计退款 − 赔付，与服务端开票核算同一口径。
     * 前端开票弹窗直接用该值预览，避免自行用 payAmount/partialRefundAmount 推算时漏掉赔付。
     */
    private BigDecimal invoiceableAmount;

    /** 退款完成时间 */
    private LocalDateTime refundTime;

    /** 商家审核备注 */
    private String refundAuditRemark;

    /** 退款申请时间 */
    private LocalDateTime refundApplyTime;

    /** 订单明细 */
    private List<OrderItemVO> items;

    /** 售后工单（商家端详情用，最新在前） */
    private List<AfterSaleTicketVO> aftersaleTickets;

    /** 是否存在待处理售后工单（商家端列表标记用） */
    private Boolean aftersalePending;

    /** 待支付订单的剩余支付时间（秒），null 表示无需倒计时 */
    private Long remainSeconds;
}
