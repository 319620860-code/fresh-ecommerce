package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商家端运力视图：本店骑手池的并单容量与占用事实。
 * 字段与 Node 演示端 {@code /api/merchant/riders/capacity} 对齐，前端同一份模板可用。
 */
@Data
public class RiderCapacityVO {

    /** 骑手总数 */
    private int total;

    /** 在线且仍有并单余量（可派）的骑手数 */
    private int idle;

    /** 满载或未上线（不可派）的骑手数 */
    private int busy;

    /** 在途订单总数（下单到送达之间占用运力的单量） */
    private int inFlightOrders;

    /** 总容量 = Σ 各骑手 max_load */
    private int totalCapacity;

    /** 剩余容量 = 总容量 − 在途订单数 */
    private int freeCapacity;

    /** 未挂骑手的最近原因（如「在线骑手已满载」），无则为 null */
    private String degradeReason;

    /** 口径说明 */
    private String note;

    /** 逐骑手明细 */
    private List<Rider> riders;

    /** 单个骑手的运力占用 */
    @Data
    public static class Rider {
        private Long id;
        private String name;
        private String phone;
        /** IDLE-在线可派 / DISPATCHED-满载占用中 / OFFLINE-未上线 */
        private String status;
        /** 该骑手名下在途订单数 */
        private long activeOrders;
        /** 并单容量上限 */
        private int maxLoad;
        /** 剩余可派单量 = maxLoad − activeOrders（不为负） */
        private long headroom;
        /** 服务半径(km) */
        private BigDecimal serviceRadiusKm;
        /** 骑手端登录账号 user.id（为空表示未开通） */
        private Long userId;
        /** 当前坐标（缺失时为 null，前端不画点） */
        private BigDecimal latitude;
        private BigDecimal longitude;
        /** 该骑手最近一单待履约订单号，便于商家直接跟进 */
        private String latestOrderNo;
    }
}
