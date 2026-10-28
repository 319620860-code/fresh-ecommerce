package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商家端运力视图：本店骑手池的空闲/占用事实。
 * 字段与 Node 演示端 {@code /api/merchant/riders/capacity} 对齐，前端同一份模板可用。
 */
@Data
public class RiderCapacityVO {

    /** 骑手总数 */
    private int total;

    /** 空闲可派单数 */
    private int idle;

    /** 已占用（在途）数 */
    private int busy;

    /** 在途订单总数（已支付/已发货/已送达，等待完成） */
    private int inFlightOrders;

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
        /** IDLE-空闲 / DISPATCHED-已派单 */
        private String status;
        /** 该骑手名下在途订单数 */
        private long activeOrders;
        /** 当前坐标（缺失时为 null，前端不画点） */
        private BigDecimal latitude;
        private BigDecimal longitude;
        /** 该骑手最近一单待履约订单号，便于商家直接跟进 */
        private String latestOrderNo;
    }
}
