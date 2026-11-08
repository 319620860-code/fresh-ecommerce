package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 券模板核销统计：全部口径直接由 user_coupon 实际行数派生，
 * 「领取」只计非 VOID 行（VOID 是发放后作废的追溯行，不能算进领取量）。
 */
@Data
public class CouponStatsVO {

    private Long templateId;

    private String name;

    /** 1-启用 0-停用 */
    private Integer status;

    /** 发行总量（0=不限量） */
    private Integer totalCount;

    /** 实际领取数 = 非 VOID 行数（统计口径以此为准） */
    private Integer claimedCount;

    /** 模板字段 claimed_count 的存储值（与实际不一致时 consistent=false，供对账） */
    private Integer storedClaimedCount;

    private Integer usedCount;

    private Integer unusedCount;

    private Integer expiredCount;

    /** 作废数（status=VOID） */
    private Integer voidCount;

    /** 剩余可领数量；总量不限时返回 -1 */
    private Integer remainCount;

    /** 核销率 = 使用数 / 实际领取数，四位小数（0~1） */
    private BigDecimal redeemRate;

    /** 存储计数与实际行数是否一致 */
    private boolean consistent;
}
