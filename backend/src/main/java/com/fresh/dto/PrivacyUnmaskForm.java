package com.fresh.dto;

import lombok.Data;

/**
 * 隐私明文查看请求。
 */
@Data
public class PrivacyUnmaskForm {

    /** RISK_EVENT / ORDER */
    private String scene;

    /** 风控事件 id 或订单号 */
    private String id;

    /** 查看原因（必填，落审计） */
    private String reason;
}
