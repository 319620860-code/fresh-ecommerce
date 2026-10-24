package com.fresh.dto;

import lombok.Data;

/**
 * 部分退款的「按行退款」入参（P3-1）。
 *
 * <p>前端在订单详情里勾选要退的商品与件数后提交；为空或 null 表示整单全额退款，
 * 走原有的「退款即取消订单」链路。</p>
 */
@Data
public class RefundLine {

    /** order_item.id（必须是本单的明细，服务层校验归属） */
    private Long orderItemId;

    /** 本次退款件数（1 ≤ quantity ≤ 该行剩余可退件数） */
    private Integer quantity;
}
