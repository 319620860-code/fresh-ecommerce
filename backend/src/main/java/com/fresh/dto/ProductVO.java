package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 商品列表项 VO（含分类名、店铺名、临期折扣信息）。
 */
@Data
public class ProductVO {

    private Long id;

    private String name;

    private String subtitle;

    /** 主图（演示数据为 emoji，http(s) 开头为真实图片） */
    private String mainImage;

    /** 售价（若存在生效中的临期折扣，为折后价） */
    private BigDecimal price;

    /** 移动加权平均成本价（仅商家端返回，C 端不赋值以防泄露） */
    private BigDecimal costPrice;

    /** 原价（划线价） */
    private BigDecimal originalPrice;

    /** 临期折扣价（无折扣为 null） */
    private BigDecimal discountPrice;

    /** 临期折扣率（无折扣为 null） */
    private BigDecimal discountRate;

    private Integer stock;

    /** 库存预警阈值（商家端使用） */
    private Integer alertThreshold;

    /** 上架状态：1-上架 0-下架（商家端使用） */
    private Integer status;

    private String unit;

    /** 标重（克）：按重量售卖生鲜的标称重量（D2 规格透明） */
    private Integer specWeight;

    /** 允许偏差率（如 0.05=5%） */
    private BigDecimal weightTolerance;

    /** 质检报告图片 URL（D3 品质可视化） */
    private String qualityReportUrl;

    /** 质检报告名称 */
    private String qualityReportName;

    /** 份量标签（D6）：SMALL-一人份小包装 FAMILY-家庭装 */
    private String servingTag;

    private String originPlace;

    private LocalDate expiryDate;

    /** 新鲜度分级：FRESH-生鲜 COLD-冰鲜 FROZEN-冷冻 */
    private String freshnessLevel;

    /** 温区：COLD-冷藏 FROZEN-冷冻 NORMAL-常温 AMBIENT-环境（冷链监控页用） */
    private String tempZone;

    /** 是否必须冷链：1-是 0-否 */
    private Integer coldChainRequired;

    private Integer sales;

    private Long categoryId;

    private String categoryName;

    private Long merchantId;

    private String merchantName;

    /** 推荐理由（仅智能推荐接口返回，如「同分类·热销」） */
    private String recommendReason;

    /** 推荐得分（仅智能推荐接口返回，用于调试/展示） */
    private Double recommendScore;

    /** 新店扶持：商家入驻 ≤ merchant.new-boost.days 天时为 true（前端渲染「新店」角标） */
    private Boolean newMerchant;

    /** 改价告警码（仅商家改价接口返回）：MARGIN_BELOW_FLOOR；正常保存为 null */
    private String priceWarningCode;

    /** 改价告警说明（与 priceWarningCode 成对返回，前端可直接提示） */
    private String priceWarningMessage;
}
