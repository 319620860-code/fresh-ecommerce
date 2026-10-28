package com.fresh.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.math.BigDecimal;

/** 平台处理介入工单：REFUND-先行退款 URGE-责令商家限时处理 REJECT-驳回介入。 */
@Data
public class PlatformTicketHandleForm {

    @NotBlank(message = "处理动作不能为空")
    private String action;

    private String remark;

    /** OTHER 类型未核算金额时，由平台填写本次退款金额 */
    private BigDecimal refundAmount;
}
