package com.fresh.common;

/**
 * 配送时效不可达原因码（P0-2）。
 *
 * <p>判定顺序固定为：坐标完整性 → 门店半径 → 城市是否有配送区域 → 区县冷链覆盖
 * → 营业时段 → 运力可派。前五步任一不满足都只降级 {@link DeliveryMode#STANDARD}
 * 并给出原因码，只有 {@link #CITY_UNSUPPORTED}（城市完全不支持配送）才拒单。</p>
 */
public enum DeliveryReasonCode {

    /** 门店或收货地址缺少可用坐标（address.latitude/longitude 可空） */
    NO_COORD("NO_COORD", "缺少门店或收货地址坐标", "补充坐标后可重新判定半小时达"),

    /** 收货地址落在门店配送半径之外 */
    OUT_OF_RADIUS("OUT_OF_RADIUS", "超出本店配送半径", "已按标准配送"),

    /** 收货城市不在任何配送区域（唯一拒单原因） */
    CITY_UNSUPPORTED("CITY_UNSUPPORTED", "该城市不在配送范围内", "请更换收货地址后再下单"),

    /** 区县未被冷链配送区域覆盖（仅冷链订单参与判定） */
    DISTRICT_UNSUPPORTED("DISTRICT_UNSUPPORTED", "该区县不支持冷链配送", "已按标准配送"),

    /** 当前不在门店自设的半小时达营业时段 */
    OFF_HOURS("OFF_HOURS", "当前不在半小时达营业时段", "已按标准配送"),

    /** 自有运力渠道下无在线、有余量且在服务半径内的骑手 */
    NO_RIDER("NO_RIDER", "本店暂无可用骑手运力", "已按标准配送");

    private final String code;
    private final String label;
    private final String suggestion;

    DeliveryReasonCode(String code, String label, String suggestion) {
        this.code = code;
        this.label = label;
        this.suggestion = suggestion;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public String suggestion() {
        return suggestion;
    }

    /** 是否属于拒单原因：六个原因码里只有「城市完全不支持配送」不允许下单 */
    public boolean rejectsOrder() {
        return this == CITY_UNSUPPORTED;
    }

    /** 给用户看的一句话 */
    public String message() {
        return label + "，" + suggestion;
    }

    /** 归一化：未知/空值返回 null（历史订单或未降级订单不强制归因） */
    public static DeliveryReasonCode fromCode(String code) {
        if (code == null) {
            return null;
        }
        for (DeliveryReasonCode reason : values()) {
            if (reason.code.equalsIgnoreCase(code.trim())) {
                return reason;
            }
        }
        return null;
    }
}
