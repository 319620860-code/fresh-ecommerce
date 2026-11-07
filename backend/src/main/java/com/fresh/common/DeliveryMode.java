package com.fresh.common;

/**
 * 配送模式（P0-2 半小时达口径统一）。
 *
 * <p>承诺与执行同源：下单时由 {@code DeliveryEligibilityService} 判定一次，
 * 订单上的 {@code delivery_mode} 直接取判定结果，不再由城市级 {@code half_hour_supported}
 * 与实际门店半径各算一套。</p>
 */
public enum DeliveryMode {

    /** 标准配送：不受 30 分钟承诺约束 */
    STANDARD("STANDARD", "标准配送"),

    /** 半小时达：拣货 5 分钟 + 配送 25 分钟，承诺送达 now+30min */
    HALF_HOUR("HALF_HOUR", "预计 30 分钟达");

    private final String code;
    private final String label;

    DeliveryMode(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    /** 归一化：未知/空值按标准配送（fail-safe，不把脏数据当成时效承诺） */
    public static DeliveryMode fromCode(String code) {
        if (code == null) {
            return STANDARD;
        }
        for (DeliveryMode mode : values()) {
            if (mode.code.equalsIgnoreCase(code.trim())) {
                return mode;
            }
        }
        return STANDARD;
    }
}
