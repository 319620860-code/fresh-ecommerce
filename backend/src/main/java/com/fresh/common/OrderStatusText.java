package com.fresh.common;

import java.util.Map;

/**
 * 订单状态文案唯一来源。
 *
 * <p>用户端 / 商家端 / 订单详情统一使用 {@link #userText(String)}（订单生命周期语义）；
 * 管理端运营视图统一使用 {@link #opsText(String)}（履约阶段语义：待发货 / 配送中 / 已送达）。
 * 禁止在各 Service 内再自建状态文案 Map，避免同一状态在三端或管理端内部出现多套文案。</p>
 */
public final class OrderStatusText {

    private static final Map<String, String> USER = Map.of(
            "CREATED", "待支付",
            "PAID", "已支付",
            "SHIPPED", "已发货",
            "DELIVERED", "已收货",
            "COMPLETED", "已完成",
            "CANCELLED", "已取消");

    private static final Map<String, String> OPS = Map.of(
            "CREATED", "待支付",
            "PAID", "待发货",
            "SHIPPED", "配送中",
            "DELIVERED", "已送达",
            "COMPLETED", "已完成",
            "CANCELLED", "已取消");

    private OrderStatusText() {
    }

    /** 用户/商家视角：已支付、已发货、已收货 */
    public static String userText(String status) {
        if (status == null) {
            return "";
        }
        return USER.getOrDefault(status, status);
    }

    /** 管理端运营视角：待发货、配送中、已送达 */
    public static String opsText(String status) {
        if (status == null) {
            return "未知";
        }
        return OPS.getOrDefault(status, status);
    }
}
