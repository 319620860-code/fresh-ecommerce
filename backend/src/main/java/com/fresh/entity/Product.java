package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商品（含生鲜特色字段：保质期、新鲜度分级、冷链要求）。
 */
@Data
@TableName("product")
public class Product {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属商家 merchant.id */
    private Long merchantId;

    /** 所属分类 category.id */
    private Long categoryId;

    /** 商品名称 */
    private String name;

    /** 副标题/卖点 */
    private String subtitle;

    /** 主图 */
    private String mainImage;

    /** 图集，逗号分隔 */
    private String images;

    /** 售价 */
    private BigDecimal price;

    /** 移动加权平均成本价（采购入库时更新，毛利/库存金额计算基础） */
    private BigDecimal costPrice;

    /** 原价（划线价） */
    private BigDecimal originalPrice;

    /** 库存 */
    private Integer stock;

    /** 履约模式（P0-1 零库存现采现发）：HOLD-平台持库（本地现货，可半小时达） DROPSHIP-产地直发（跳过平台库存扣减，下单即向供应商下发采购单，不开半小时达） */
    private String fulfillmentMode;

    /** 库存预警阈值：库存低于该值触发预警 */
    private Integer alertThreshold;

    /** 计量单位 */
    private String unit;

    /** 产地 */
    private String originPlace;

    /** 保质期天数 */
    private Integer shelfLifeDays;

    /** 生产/采摘日期 */
    private LocalDate productionDate;

    /** 到期日期（临期折扣计算依据） */
    private LocalDate expiryDate;

    /** 新鲜度分级：FRESH-生鲜 COLD-冰鲜 FROZEN-冷冻 */
    private String freshnessLevel;

    /** 是否必须冷链运输：1-是 0-否 */
    private Integer coldChainRequired;

    /** 存储温区（论文「不足与展望」4.3 多温区）：COLD-冷藏0~4℃ FROZEN-冷冻≤-18℃ NORMAL-常温 AMBIENT- ambient */
    private String tempZone;

    /** 标重（克）：按重量售卖的生鲜标称重量，用于缺重少称公示与自动补差（D2） */
    private Integer specWeight;

    /** 允许偏差率（如 0.05 = 5%）：实重在标重×(1-容忍) 之内视为正常损耗，无需补差（D2） */
    private java.math.BigDecimal weightTolerance;

    /** 质检报告图片 URL（D3 品质可视化，详情页溯源卡片展示） */
    private String qualityReportUrl;

    /** 质检报告名称（如「2026-10 批次农残检测报告」） */
    private String qualityReportName;

    /** 份量标签（D6 场景适配）：SMALL-一人份小包装 FAMILY-家庭装（NULL-未标注） */
    private String servingTag;

    /** 销量 */
    private Integer sales;

    /** 上架状态：1-上架 0-下架 */
    private Integer status;

    /** 商品详情 */
    private String description;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
