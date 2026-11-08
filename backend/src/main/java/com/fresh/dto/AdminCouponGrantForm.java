package com.fresh.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 平台端按用户发券表单（批量/定向共用同一个入口：userIds 列表即定向名单）。
 */
@Data
public class AdminCouponGrantForm {

    @NotEmpty(message = "请选择要发放的用户")
    @Size(max = 200, message = "单次最多发放 200 个用户")
    private List<Long> userIds;
}
