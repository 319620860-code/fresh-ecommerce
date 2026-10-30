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

    /** 高德 JS API Key（浏览器端公钥，通过环境变量 AMAP_JS_KEY 注入；未配置则前端回退矢量图） */
    @Value("${amap.js.key:}")
    private String amapJsKey;

    /** 高德 JS API 安全密钥（2021 后新建 Key 必填，环境变量 AMAP_JS_SECURITY） */
    @Value("${amap.js.security:}")
    private String amapJsSecurity;

    /** 高德地图配置：enabled=false 时前端使用内置矢量轨迹图 */
    @GetMapping("/amap")
    public Result<Map<String, Object>> amap() {
        boolean enabled = amapJsKey != null && !amapJsKey.trim().isEmpty();
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("key", enabled ? amapJsKey.trim() : null);
        data.put("securityCode", enabled && amapJsSecurity != null && !amapJsSecurity.trim().isEmpty()
                ? amapJsSecurity.trim() : null);
        return Result.success(data);
    }

    /** 满额免运费门槛（元）；<=0 表示不启用 */
    @GetMapping("/freight")
    public Result<Map<String, Object>> freight() {
        boolean enabled = freeFreightThreshold != null && freeFreightThreshold.compareTo(BigDecimal.ZERO) > 0;
        return Result.success(Map.of(
                "enabled", enabled,
                "freeFreightThreshold", enabled ? freeFreightThreshold : BigDecimal.ZERO));
    }
}
