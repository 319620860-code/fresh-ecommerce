package com.fresh.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 商家维护商品规格的表单（P2-C2 轻量规格）。
 */
@Data
public class ProductSpecForm {

    @NotBlank(message = "规格名不能为空")
    @Size(max = 40, message = "规格名不能超过 40 字")
    private String specName;

    @Size(max = 200, message = "规格属性不能超过 200 字")
    private String specAttrs;

    @Min(value = 0, message = "规格标重不能为负数")
    private Integer specWeight;

    @NotNull(message = "请输入规格售价")
    @DecimalMin(value = "0.01", message = "规格售价必须大于 0")
    private BigDecimal price;

    @DecimalMin(value = "0.00", message = "规格划线价不能为负数")
    private BigDecimal originalPrice;

    /** 1-启用 0-停用，缺省启用 */
    private Integer status;

    /** 展示排序（升序） */
    private Integer sort;
}
