package com.fresh.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 券模板上下架表单：1-启用 0-停用。
 */
@Data
public class AdminCouponStatusForm {

    @NotNull(message = "券状态不合法")
    @Min(value = 0, message = "券状态不合法")
    @Max(value = 1, message = "券状态不合法")
    private Integer status;
}
