package com.fresh.controller;

import com.fresh.common.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 公开配置接口（无需登录）：向前端暴露营销/履约规则相关的只读参数。
 * 当前提供满额免运费门槛，驱动购物车与结算页的「再买 X 元免运费」凑单提示。
 */
@RestController
@RequestMapping("/api/config")
public class PublicConfigController {

    @Value("${order.free.freight.threshold:0}")
    private BigDecimal freeFreightThreshold;

    /** 满额免运费门槛（元）；<=0 表示不启用 */
    @GetMapping("/freight")
    public Result<Map<String, Object>> freight() {
        boolean enabled = freeFreightThreshold != null && freeFreightThreshold.compareTo(BigDecimal.ZERO) > 0;
        return Result.success(Map.of(
                "enabled", enabled,
                "freeFreightThreshold", enabled ? freeFreightThreshold : BigDecimal.ZERO));
    }
}
