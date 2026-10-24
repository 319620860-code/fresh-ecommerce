package com.fresh.dto;

import lombok.Data;

/**
 * 开票申请表单（P3-3）。
 */
@Data
public class InvoiceForm {

    /** 订单号 */
    private String orderNo;

    /** PERSONAL-个人 COMPANY-企业 */
    private String type;

    /** 发票抬头 */
    private String title;

    /** 纳税人识别号（企业必填） */
    private String taxNo;

    /** 开票内容，默认「生鲜商品」 */
    private String content;

    private String email;

    private String remark;
}
