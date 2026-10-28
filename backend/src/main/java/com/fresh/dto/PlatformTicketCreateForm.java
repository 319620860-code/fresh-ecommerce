package com.fresh.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 用户发起平台介入的入参（类型与金额由服务端按订单事实核算）。 */
@Data
public class PlatformTicketCreateForm {

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    /** DELAY / REFUND_REJECTED / AFTERSALE_REJECTED / OTHER；为空时由系统识别 */
    private String type;

    @NotBlank(message = "请填写问题描述")
    @Size(min = 10, max = 500, message = "问题描述需 10-500 字，请补充现场细节")
    private String reason;

    /** 联系电话（可选，默认取收货手机号） */
    private String contactPhone;
}
