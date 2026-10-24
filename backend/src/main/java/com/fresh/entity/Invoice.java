package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子发票（P3-3）。
 *
 * <p>状态机：APPLIED（已申请）→ ISSUED（已开票，生成发票号）→ CANCELLED（红冲）。
 * 一单一票：同一订单同时只允许一张非 CANCELLED 的发票，退款后自动红冲并释放额度。</p>
 */
@Data
@TableName("invoice")
public class Invoice {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 发票号码（开票时生成；未开票为 null） */
    private String invoiceNo;

    private Long orderId;

    private String orderNo;

    private Long userId;

    private Long merchantId;

    /** PERSONAL-个人 COMPANY-企业 */
    private String type;

    /** 发票抬头 */
    private String title;

    /** 纳税人识别号（企业必填） */
    private String taxNo;

    /** 开票内容 */
    private String content;

    /** 开票金额（实付 - 已退款） */
    private BigDecimal amount;

    /** APPLIED-待开票 ISSUED-已开票 CANCELLED-已红冲 */
    private String status;

    private String remark;

    private LocalDateTime applyTime;

    private LocalDateTime issueTime;

    private LocalDateTime cancelTime;

    private LocalDateTime createdAt;
}
