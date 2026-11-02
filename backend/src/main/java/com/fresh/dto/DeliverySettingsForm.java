package com.fresh.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalTime;

/**
 * 半小时达设置表单。
 */
@Data
public class DeliverySettingsForm {

    @NotNull(message = "请选择是否开通半小时达")
    private Boolean halfHourEnabled;

    @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
    private LocalTime businessStart;

    @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
    private LocalTime businessEnd;

    /** 配送运力渠道：SELF-自有运力(默认) PLATFORM-平台运力(达达模拟) */
    private String deliveryChannel;
}
