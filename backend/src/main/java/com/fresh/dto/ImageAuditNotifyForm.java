package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 图片巡检整改提醒下发请求：不传 productIds = 全部不合规商品。
 */
@Data
public class ImageAuditNotifyForm {

    /** 指定下发的商品；空 = 全部不合规商品 */
    private List<Long> productIds;
}
