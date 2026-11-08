package com.fresh.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量/定向发券结果：成功与失败都逐用户给明细，不做静默跳过。
 */
@Data
public class CouponGrantResultVO {

    private Long templateId;

    private String templateName;

    /** 本次请求的用户数（已去重） */
    private int requested;

    private int granted;

    private int failed;

    /** 发完后剩余可领数量；总量不限时 -1 */
    private int remainCount;

    private List<Detail> details = new ArrayList<>();

    @Data
    public static class Detail {
        private Long userId;
        private boolean success;
        /** 失败原因（成功时为 null） */
        private String reason;
        private String couponCode;
    }
}
