package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单主表（收货信息为地址快照，防止历史订单受地址修改影响）。
 * 注意：order 是 MySQL 保留字，表名必须用反引号包裹。
 */
@Data
@TableName("`order`")
public class Order {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单编号 */
    private String orderNo;

    /** 订单组号（跨店合单；单店铺订单=自身订单号，历史单为空） */
    private String groupNo;

    /** 下单用户 user.id */
    private Long userId;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 收货地址 address.id（配送地图用；历史订单由迁移脚本按收货人+电话回填） */
    private Long addressId;

    /** 商品总金额 */
    private BigDecimal totalAmount;

    /** 运费 */
    private BigDecimal freightAmount;

    /** 实付金额 */
    private BigDecimal payAmount;

    /** 状态：CREATED-待支付 PAID-已支付 SHIPPED-已发货 DELIVERED-已收货 COMPLETED-已完成 CANCELLED-已取消 */
    private String status;

    /** 订单类型：NORMAL-普通 SECKILL-秒杀 PRESALE-预售 */
    private String orderType;

    /** 预计发货时间（预售单） */
    private LocalDateTime expectedDeliveryTime;

    /** 配送方式：NORMAL-普通 COLD_CHAIN-冷链 */
    private String deliveryType;

    /** 冷链运单号（冷链订单发货时生成，温度记录按此追溯承运段） */
    private String waybillNo;

    /** 配送模式：STANDARD-标准配送 HALF_HOUR-半小时达 */
    private String deliveryMode;

    /**
     * 半小时达不可达原因码（P0-2）：NO_COORD / OUT_OF_RADIUS / CITY_UNSUPPORTED /
     * DISTRICT_UNSUPPORTED / OFF_HOURS / NO_RIDER；NULL 表示未降级或历史订单
     */
    private String deliveryReasonCode;

    /**
     * 运力风险标记：1=已给出半小时达承诺、但当前已无可派运力（订单 138 缺口回写）；
     * 恢复有运力后置 0，不改配送模式与承诺时间，仅留痕供运营筛单。
     */
    private Integer capacityRisk;

    /** 运力风险原因码：当前固定 NO_RIDER；恢复后置 NULL */
    private String capacityRiskReason;

    /** 最近一次进入运力风险的时间；恢复后保留，作为历史痕迹 */
    private LocalDateTime capacityRiskAt;

    /** 运力风险处置时间：非空即从后台风险清单移出（派单/联系商家/标记处理） */
    private LocalDateTime capacityRiskHandledAt;

    /** 运力风险处置动作：ASSIGN_RIDER / CONTACT_MERCHANT / MARK_HANDLED */
    private String capacityRiskHandledAction;

    /** 运力风险处置备注 */
    private String capacityRiskHandledRemark;

    /** 最近一次联系商家的时间 */
    private LocalDateTime capacityRiskContactedAt;

    /** 履约模式（P0-1 零库存现采现发）：HOLD-平台持库 DROPSHIP-产地直发（跳过平台库存扣减，向供应商下发采购单） */
    private String fulfillmentMode;

    /** 预计送达时间（半小时达订单，下单时按「拣货5分钟+配送25分钟」规则计算） */
    private LocalDateTime expectedArrivalTime;

    /** 配送直线距离（km）：门店→收货地址（地理围栏/骑手调度计算，论文 4.4） */
    private java.math.BigDecimal deliveryDistanceKm;

    /** 预计送达时长（分钟）：基于直线距离与配送模式估算（论文 4.4 简化 ETA） */
    private Integer etaMinutes;

    /** 调度骑手 id（就近匹配的最近空闲骑手） */
    private Long riderId;

    /** 调度骑手名称 */
    private String riderName;

    /** 配送渠道快照：SELF-自有运力 PLATFORM-平台运力（NULL=历史单按 SELF 理解） */
    private String deliveryChannel;

    /** 平台运单号（平台运力渠道，mock 达达） */
    private String platformShipNo;

    /** 平台骑手（姓名+电话快照） */
    private String platformRider;

    /** 站外投放渠道短码（?src= 经请求头带回建单；NULL=自然流量或历史单，读数里归 (direct) 桶） */
    private String trafficSource;

    /** 收货人（快照） */
    private String receiverName;

    /** 收货电话（快照） */
    private String receiverPhone;

    /** 完整收货地址（快照） */
    private String receiverAddress;

    /** 订单备注 */
    private String remark;

    /** 期望配送日期（用户选择的送达日，如 2026-10-19） */
    private java.time.LocalDate deliveryDate;

    /** 期望配送时段（如 09:00-11:00 / 当日即时达 等） */
    private String deliverySlot;

    /** 使用的优惠券 user_coupon.id（单券场景 / 多券时取第一张） */
    private Long couponId;

    /** 使用的多张优惠券 id，逗号分隔（多券叠加场景） */
    private String couponIds;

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

    /** 支付时间 */
    private LocalDateTime payTime;

    /** 发货时间 */
    private LocalDateTime shipTime;

    /** 收货时间 */
    private LocalDateTime receiveTime;

    /** 取消原因 */
    private String cancelReason;

    /** 退款状态：NONE-无退款 APPLIED-已申请 APPROVED-已同意(执行中) REJECTED-已驳回 REFUNDED-已退款 */
    private String refundStatus;

    /** 退款单号 */
    private String refundNo;

    /** 退款原因（用户填写） */
    private String refundReason;

    /** 退款金额（实付金额快照） */
    private java.math.BigDecimal refundAmount;

    /** 退款完成时间 */
    private java.time.LocalDateTime refundTime;

    /** 商家审核备注 */
    private String refundAuditRemark;

    /** 已部分退款累计额（P3-1：部分退款不改订单状态，只累计此金额） */
    private BigDecimal partialRefundAmount;

    /** 退款申请时间 */
    private java.time.LocalDateTime refundApplyTime;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
