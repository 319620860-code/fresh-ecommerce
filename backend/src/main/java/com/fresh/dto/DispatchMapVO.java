package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 配送地图数据（论文「不足与展望」4.4：地理围栏 + 骑手调度的可视化）。
 *
 * <p>订单详情页优先用高德 JS API 渲染：门店（含配送半径圈）、收货地址、调度骑手，
 * 以及高德 Web 服务返回的真实驾车路径；无 Key 或调用失败时前端回退矢量轨迹图。</p>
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

    /** 高德驾车路径（未配置 Web 服务 Key 或调用失败时为 null） */
    private RouteInfo route;

    @Data
    public static class RouteInfo {
        /** 驾车路径里程（km），与直线距离区分 */
        private BigDecimal distanceKm;
        /** 驾车用时（分钟，含实时路况） */
        private Integer durationMinutes;
        /** 数据来源：amap */
        private String source;
        /** 路径点 [lng, lat]，前端用于绘制真实路线 */
        private List<double[]> polyline;
    }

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
        /** 配送进度 0~1：已发货时长 ÷ 预计时长 */
        private Double progress;
        /** route-沿真实路网插值得到；seed-没有可用路径时回落到骑手表登记坐标 */
        private String positionSource;
    }
}
