package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 后台运力风险清单行：已承诺半小时达、但当前已无可派运力的在途订单。
 *
 * <p>字段与 Mock 管理端保持同形（状态/配送模式/门店信息/骑手负载/脱敏收件人），
 * 便于前端同一套表格直接渲染。收件人默认脱敏，明文必须走隐私审计接口。</p>
 */
@Data
public class CapacityRiskOrderVO {

    /** 订单 id（与 Mock 的 id 对齐） */
    private Long id;

    /** 兼容旧字段：与 id 同值 */
    private Long orderId;
    private String orderNo;
    private Long merchantId;
    private String merchantName;
    private String merchantContactName;
    private String merchantContactPhone;
    /** 订单状态 PAID/SHIPPED */
    private String status;
    private String statusText;
    /** 恒为 HALF_HOUR（清单口径） */
    private String deliveryMode;
    private String deliveryModeText;
    /** 已给出的承诺送达时间（不会被风险标记改写） */
    private LocalDateTime expectedArrivalTime;
    /** 承诺时间不变（风险处置不撤销已给出的承诺） */
    private Boolean promiseUnchanged;
    private Long riderId;
    private String riderName;
    /** 该单所属骑手当前在手单数 / 并单上限 */
    private Integer riderLoad;
    private Integer riderMaxLoad;
    /** 本店在线骑手数与其中仍有并单余量的人数 */
    private Integer onlineRiderCount;
    private Integer freeRiderCount;
    private String merchantAuditStatus;
    private String merchantStatusText;
    private String merchantBusinessHours;
    /** 风险原因码，当前固定 NO_RIDER */
    private String capacityRiskReason;
    private String capacityRiskReasonLabel;
    private String capacityRiskText;
    /** 最近一次进入风险的时间 */
    private LocalDateTime capacityRiskAt;
    /** 最近一次联系商家的时间 */
    private LocalDateTime capacityRiskContactedAt;
    /** 最近一次处置动作 */
    private String capacityRiskContactedAction;
    /** 脱敏后的收件信息 */
    private String receiverName;
    private String receiverPhone;
    private String receiverAddress;
    private LocalDateTime createdAt;
}
