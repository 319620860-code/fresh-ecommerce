package com.fresh.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 商家端商品新建/编辑表单。
 *
 * <p>约束由 JSR-303 在进入业务层前完成校验（控制器方法使用 {@code @Valid}），
 * 服务层只保留跨字段的业务校验。</p>
 */
@Data
public class MerchantProductForm {

    @NotBlank(message = "商品名称不能为空")
    @Size(max = 60, message = "商品名称不能超过 60 字")
    private String name;

    @Size(max = 80, message = "副标题不能超过 80 字")
    private String subtitle;

    private String mainImage;

    private String images;

    @NotNull(message = "请选择商品分类")
    private Long categoryId;

    @NotNull(message = "请输入售价")
    @DecimalMin(value = "0.01", message = "售价必须大于 0")
    private BigDecimal price;

    private BigDecimal originalPrice;

    @NotNull(message = "请输入库存")
    @Min(value = 0, message = "库存不能为负数")
    private Integer stock;

    /** 库存预警阈值 */
    @Min(value = 0, message = "预警阈值不能为负数")
    private Integer alertThreshold;

    private String unit;

    private String originPlace;

    /** 标重（克）：按重量售卖的生鲜标称重量，用于缺重公示与自动补差（D2） */
    @Min(value = 1, message = "标重必须大于 0（克）")
    private Integer specWeight;

    /** 允许偏差率（如 0.05=5%）：实重在标重×(1-容忍) 内视为正常损耗（D2） */
    @DecimalMin(value = "0.00", message = "允许偏差率不能为负")
    private java.math.BigDecimal weightTolerance;

    /** 质检报告图片 URL（D3 品质可视化，经商品图片上传接口获得） */
    private String qualityReportUrl;

    /** 质检报告名称（如「2026-10 批次农残检测报告」） */
    @Size(max = 120, message = "质检报告名称不能超过 120 字")
    private String qualityReportName;

    /** 份量标签（D6）：SMALL-一人份小包装 FAMILY-家庭装 */
    @Pattern(regexp = "SMALL|FAMILY", message = "份量标签只能是 SMALL / FAMILY")
    private String servingTag;

    @Min(value = 0, message = "保质期天数不能为负数")
    private Integer shelfLifeDays;

    private LocalDate productionDate;

    private LocalDate expiryDate;

    /** FRESH-生鲜 COLD-冰鲜 FROZEN-冷冻 */
    @Pattern(regexp = "FRESH|COLD|FROZEN", message = "新鲜度分级只能是 FRESH / COLD / FROZEN")
    private String freshnessLevel;

    /** 是否需冷链：1-是 0-否 */
    private Integer coldChainRequired;

    @Size(max = 500, message = "商品描述不能超过 500 字")
    private String description;
}
