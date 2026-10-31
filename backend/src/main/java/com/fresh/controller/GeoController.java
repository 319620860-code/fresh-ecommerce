package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.service.AmapWebService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 地址地理编码（高德 Web 服务，服务端调用；Key 不下发前端）。
 * 仅登录用户可用，并纳入枚举限流，避免第三方配额被脚本刷光。
 */
@RestController
@RequestMapping("/api/geo")
public class GeoController {

    @Autowired
    private AmapWebService amapWebService;

    @GetMapping("/geocode")
    public Result<Map<String, Object>> geocode(@RequestParam String address) {
        String text = address == null ? "" : address.trim();
        if (!StringUtils.hasText(text)) {
            throw new BizException("请填写完整地址");
        }
        if (text.length() > 120) {
            throw new BizException("地址过长，请精简到 120 字以内");
        }
        if (!amapWebService.enabled()) {
            throw new BizException("地址自动定位暂未开通，请手动填写经纬度");
        }
        AmapWebService.GeoPoint point = amapWebService.geocode(text);
        if (point == null) {
            throw new BizException("未能解析该地址，请检查省市区与详细地址");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("address", text);
        data.put("formattedAddress", point.formattedAddress());
        // 区县级结果没有可用坐标：如实返回 null，但结构化区县仍可用于前端校准
        data.put("latitude", point.hasCoordinate() ? point.latitude() : null);
        data.put("longitude", point.hasCoordinate() ? point.longitude() : null);
        data.put("province", point.province());
        data.put("city", point.city());
        data.put("district", point.district());
        data.put("source", "amap");
        return Result.success(data);
    }
}
