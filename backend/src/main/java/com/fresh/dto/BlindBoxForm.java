package com.fresh.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** 商家创建惜食盲盒：内容是临期商品的打包组合，用户购买前不可见 */
@Data
public class BlindBoxForm {

    @NotBlank(message = "请填写盲盒名称")
    @Size(max = 60, message = "盲盒名称最多 60 字")
    private String title;

    @Size(max = 200, message = "描述最多 200 字")
    private String description;

    @NotNull(message = "请填写盲盒价格")
    @DecimalMin(value = "0.01", message = "盲盒价格必须大于 0")
    private BigDecimal price;

    @NotNull(message = "请填写可售份数")
    @Min(value = 1, message = "库存至少 1 份")
    @Max(value = 999, message = "库存最多 999 份")
    private Integer stock;

    @Size(max = 255, message = "封面地址过长")
    private String coverImage;

    @NotEmpty(message = "请选择盲盒内商品")
    @Size(max = 6, message = "盲盒最多装 6 件商品")
    private List<@Valid Item> items;

    @Data
    public static class Item {
        @NotNull(message = "商品不能为空")
        private Long productId;

        @NotNull(message = "数量不能为空")
        @Min(value = 1, message = "数量至少 1 件")
        @Max(value = 5, message = "单件商品最多 5 份")
        private Integer quantity;
    }
}
