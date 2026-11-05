package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单组（跨店合单支付的「一笔账单」）。
 *
 * <p>一笔支付宝交易覆盖一组 {@link Order}（按 merchantId 拆分出的店铺订单）：
 * 组号即 out_trade_no，组级状态是支付确认的 CAS 闸门——只有组状态
 * CREATED→PAID 成功、且全部子单 CREATED→PAID 成功，整组才算支付成功。</p>
 */
@Data
@TableName("order_group")
public class OrderGroup {

    public static final String STATUS_CREATED = "CREATED";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_CLOSED = "CLOSED";

    /** 关闭原因：用户主动取消整单 */
    public static final String CLOSE_REASON_USER_CANCEL = "USER_CANCEL";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 组号（唯一业务单号，同时作为支付宝 out_trade_no） */
    private String groupNo;

    private Long userId;

    /** 组内店铺数 */
    private Integer merchantCount;

    /** 组内商品总金额（会员价合计） */
    private BigDecimal totalAmount;

    /** 运费合计（各店铺分别计算后求和） */
    private BigDecimal freightAmount;

    private BigDecimal couponDiscount;

    /** 会员折扣合计（统计口径，不参与实付计算——会员价已体现在 totalAmount） */
    private BigDecimal memberDiscount;

    private Integer pointsUsed;

    private BigDecimal pointsDiscount;

    private BigDecimal discountAmount;

    /** 组实付 = 商品总额 + 运费 - 券 - 积分 */
    private BigDecimal payAmount;

    /** CREATED-待支付 PAID-已支付 CLOSED-已关闭（整组回滚） */
    private String status;

    /** 组支付单号（= groupNo） */
    private String payNo;

    private String closeReason;

    private String remark;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
