package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 配送地图数据（论文「不足与展望」4.4：地理围栏 + 骑手调度的可视化）。
 *
 * <p>订单详情页用 Leaflet + OpenStreetMap 渲染：门店（含配送半径圈）、收货地址、
 * 调度骑手位置与门店→地址直线。坐标缺失的项为 null，前端按需降级隐藏。</p>
 */
@Data
public class DispatchMapVO {

    /** 配送直线距离（km） */
    private BigDecimal distanceKm;

    /** 预计送达时长（分钟） */
    private Integer etaMinutes;

    /** 门店（含配送半径） */
    private MerchantPoint merchant;

    /** 收货地址 */
    private AddressPoint address;

    /** 调度骑手 */
    private RiderPoint rider;

    @Data
    public static class MerchantPoint {
        private String name;
        private BigDecimal latitude;
        private BigDecimal longitude;
        /** 配送半径（km），前端画围栏圈 */
        private BigDecimal radiusKm;
    }

    @Data
    public static class AddressPoint {
        /** 完整收货地址文本 */
        private String text;
        private BigDecimal latitude;
        private BigDecimal longitude;
    }

    @Data
    public static class RiderPoint {
        private String name;
        private BigDecimal latitude;
        private BigDecimal longitude;
        /** 状态：IDLE-空闲 DISPATCHED-已派单 */
        private String status;
    }
}
