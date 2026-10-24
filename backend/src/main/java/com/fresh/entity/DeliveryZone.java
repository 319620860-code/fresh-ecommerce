package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 配送区域（冷链能力配置）。
 */
@Data
@TableName("delivery_zone")
public class DeliveryZone {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 区域名称 */
    private String zoneName;

    /** 覆盖城市 */
    private String city;

    /** 是否支持冷链配送：1-是 0-否 */
    private Integer coldChainSupported;

    /** 是否支持半小时达（门店覆盖区）：1-是 0-否 */
    private Integer halfHourSupported;

    /** 配送费 */
    private BigDecimal deliveryFee;

    /** 起送金额 */
    private BigDecimal minOrderAmount;

    private LocalDateTime createdAt;
}
