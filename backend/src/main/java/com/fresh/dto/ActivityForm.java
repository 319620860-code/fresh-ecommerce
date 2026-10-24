package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.validation.constraints.NotNull;

/**
 * 商家创建 / 编辑活动的表单（采纳推荐或手动新建共用）。
 *
 * <p>type 区分 SECKILL / PRESALE；预售价场景需填 deliveryTime。</p>
 */
@Data
public class ActivityForm {

    /** SECKILL / PRESALE（采纳时由系统填入，手动新建时必填） */
    private String type;

    @NotNull(message = "请选择参与商品")
    private Long productId;

    private String title;

    @NotNull(message = "请填写活动价")
    private BigDecimal price;

    @NotNull(message = "请填写活动库存")
    private Integer stock;

    private Integer limitPerUser;

    @NotNull(message = "请填写开始时间")
    private LocalDateTime startTime;

    @NotNull(message = "请填写结束时间")
    private LocalDateTime endTime;

    /** 预售发货时间（PRESALE 必填） */
    private LocalDateTime deliveryTime;
}
