package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 商品详情 VO：商品完整信息 + 商家信息 + 生效中的临期折扣 + 相关推荐。
 */
@Data
public class ProductDetailVO {

    private Long id;

    private String name;

    private String subtitle;

    private String mainImage;

    /** 图集（逗号分隔拆分） */
    private List<String> images;

    /** 售价（折后价） */
    private BigDecimal price;

    /** 原价 */
    private BigDecimal originalPrice;

    /** 临期折扣价 */
    private BigDecimal discountPrice;

    /** 临期折扣率 */
    private BigDecimal discountRate;

    private Integer stock;

    private String unit;

    /** 标重（克）：按重量售卖生鲜的标称重量，用于缺重公示（D2） */
    private Integer specWeight;

    /** 允许偏差率（如 0.05=5%），实重在此范围内视为正常损耗（D2） */
    private java.math.BigDecimal weightTolerance;

    /** 质检报告图片 URL（D3 品质可视化） */
    private String qualityReportUrl;

    /** 质检报告名称（D3 品质可视化） */
    private String qualityReportName;

    /** 份量标签（D6）：SMALL-一人份小包装 FAMILY-家庭装 */
    private String servingTag;

    private String originPlace;

    private Integer shelfLifeDays;

    private LocalDate productionDate;

    private LocalDate expiryDate;

    private String freshnessLevel;

    private Integer coldChainRequired;

    private Integer sales;

    private String description;

    private Long categoryId;

    private String categoryName;

    /** 店铺信息 */
    private Long merchantId;

    private String merchantName;

    private String merchantLogo;

    private Integer merchantColdChainCertified;

    /** 相关推荐（同分类热销） */
    private List<ProductVO> relatedProducts;
}
