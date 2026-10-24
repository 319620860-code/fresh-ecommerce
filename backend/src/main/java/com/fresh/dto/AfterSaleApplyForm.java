package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 售后工单申请入参（D1）。
 */
@Data
public class AfterSaleApplyForm {

    /** 订单编号 */
    private String orderNo;

    /** 订单明细 id；空表示整单售后 */
    private Long orderItemId;

    /** 涉及件数（默认 1，不超过该行可退件数） */
    private Integer quantity = 1;

    /** 问题类型：QUALITY-变质 WEIGHT-缺重少称 DAMAGE-破损 WRONG-错发 OTHER-其他 */
    private String type;

    /** 问题描述（必填，10~500 字） */
    private String reason;

    /** 凭证图片 URL 列表（经 /api/aftersale/evidence 上传获得；极速赔通道要求至少 1 张） */
    private List<String> evidenceUrls;

    /**
     * 缺重场景下用户实测的实重（克）。仅 WEIGHT 类型使用：
     * 系统据此与商品标重、允许偏差比对，计算自动补差金额。
     */
    private Integer actualWeight;
}
