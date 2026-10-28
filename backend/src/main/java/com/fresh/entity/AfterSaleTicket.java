package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 售后工单（D1 售后极速赔与信任修复）。
 *
 * <p>定位：用户侧「结构化举证 + 小额自动赔」入口。工单不另起退款链路，
 * 而是驱动既有的 {@code OrderService#applyRefund / auditRefund} 原子退款：
 * 低风险（凭证齐全且金额小、频次未超限）自动审核通过并原路退款；
 * 高风险转人工（PENDING），由商家后台处理，超时未处理由
 * {@code RefundAuditTimeoutTask} 按既有策略兜底（24h 催办 / 48h 自动同意）。</p>
 */
@Data
@TableName("aftersale_ticket")
public class AfterSaleTicket {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 工单编号 */
    private String ticketNo;

    private Long orderId;

    private String orderNo;

    /** 订单明细 id；空表示整单售后 */
    private Long orderItemId;

    private Long productId;

    private String productName;

    private Long userId;

    private Long merchantId;

    /** QUALITY-变质 WEIGHT-缺重少称 DAMAGE-破损 WRONG-错发 OTHER-其他 */
    private String type;

    /** 问题描述 */
    private String reason;

    /** 凭证图片 URL，逗号分隔 */
    private String evidenceUrls;

    /** 涉及件数 */
    private Integer quantity;

    /** 预估退款金额（按实付比例估算） */
    private BigDecimal applyAmount;

    /** 缺重工单：标重（克）快照 */
    private Integer specWeight;

    /** 缺重工单：实重（克）快照（优先取用户实测，其次商家拣货称重） */
    private Integer actualWeight;

    /** 缺重补差金额（元）：实重低于标重×(1-容忍) 时按缺重重量比例补偿 */
    private BigDecimal refundDiff;

    /** PENDING-待处理 REFUNDING-退款处理中（CAS 中间态） REFUNDED-已退款 REJECTED-商家已拒绝 CLOSED-已关闭 */
    private String status;

    /** 是否走了极速赔自动通道 */
    private Integer autoApproved;

    /** 风控标记：触发频次/金额上限，转人工 */
    private Integer riskFlag;

    /** 命中后的退款单号 */
    private String refundNo;

    /** 处理时限（创建 + 24h） */
    private LocalDateTime slaDeadline;

    /** 处理备注（含自动通道失败回退人工的原因） */
    private String handleRemark;

    private LocalDateTime createdAt;

    private LocalDateTime handledAt;
}
