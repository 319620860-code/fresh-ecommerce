package com.fresh.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 数据质量事件处理表单：HANDLE-已处理，IGNORE-忽略（误报/接受现状）。
 */
@Data
public class DataQualityEventHandleForm {

    @NotBlank(message = "请选择处理方式")
    @Pattern(regexp = "(?i)HANDLE|IGNORE", message = "处理方式只能是 HANDLE 或 IGNORE")
    private String action;
}
