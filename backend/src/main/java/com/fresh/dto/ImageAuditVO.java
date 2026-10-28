package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 商品图视觉一致性巡检结果。
 */
@Data
public class ImageAuditVO {

    /** 扫描商品数（仅统计有图片引用的商品） */
    private int total;

    /** 合规数 */
    private int passed;

    /** 不合规数 */
    private int failed;

    /** 合规率（%） */
    private double passRate;

    /** 不合规明细 */
    private List<Issue> issues;

    /** 整改提醒下发结果 */
    @Data
    public static class NotifyResult {
        /** 本次实际发出的提醒数 */
        private int notified;
        /** 因重复提醒或商品/商家缺失而跳过的数 */
        private int skipped;
    }

    @Data
    public static class Issue {
        private Long productId;
        private String productName;
        private String image;
        private Integer width;
        private Integer height;
        private Long sizeBytes;
        /** 问题项：尺寸过小 / 尺寸过大 / 比例偏离 / 文件过大 / 无法读取 */
        private List<String> problems;
    }
}
