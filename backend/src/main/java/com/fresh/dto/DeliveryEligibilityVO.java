package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 配送资格判定结果（P0-2）：下单主链路与结算页预检共用同一份输出。
 *
 * <p>{@code mode} 为最终承诺的配送模式；{@code reasonCode} 仅在降级为标准配送时给出，
 * 取值为 {@link com.fresh.common.DeliveryReasonCode} 的六个原因码之一；
 * {@code orderable=false} 表示城市完全不支持配送，只有这一种情况拒单。</p>
 */
@Data
public class DeliveryEligibilityVO {

    private Long merchantId;

    /** STANDARD-标准配送 HALF_HOUR-半小时达 */
    private String mode;

    /** 配送模式文案（前端直接展示） */
    private String modeText;

    /** 不可达原因码；未降级时为 null */
    private String reasonCode;

    /** 原因文案 */
    private String reasonText;

    /** 门店→收货地址直线距离（km）；坐标缺失时为 null */
    private BigDecimal distanceKm;

    /** 门店配送半径（km）；未配置时为 null */
    private BigDecimal radiusKm;

    /** 是否允许下单：仅 CITY_UNSUPPORTED 为 false */
    private boolean orderable;

    /** 给用户看的完整说明（如「超出本店配送半径，已按标准配送」） */
    private String message;

    /** 本次判定是否纳入冷链区县覆盖（下单主链路按商品温层传 true） */
    private boolean coldChainChecked;
}
