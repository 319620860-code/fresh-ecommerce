package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 冷链温控异常详情（结算前置校验 / 订单「暂缓发货」横幅共用） */
@Data
public class ColdChainIssueVO {

    private Long productId;

    private String productName;

    private String productImage;

    /** 温区：COLD / FROZEN / NORMAL / AMBIENT */
    private String zone;

    /** 实测温度（℃） */
    private BigDecimal temp;

    /** 合规下限（℃） */
    private Double zoneMin;

    /** 合规上限（℃） */
    private Double zoneMax;

    private LocalDateTime recordedAt;
}
