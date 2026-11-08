package com.fresh.dto;

import lombok.Data;

/**
 * 运力风险补派骑手请求。
 */
@Data
public class CapacityAssignForm {

    private Long riderId;

    /** 已超时订单是否确认继续配送（不改变承诺时间） */
    private Boolean force;
}
