package com.fresh.controller;

import com.fresh.common.Result;
import com.fresh.entity.DeliveryZone;
import com.fresh.mapper.DeliveryZoneMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 配送区域接口（公开只读）：前端结算页据此展示运费与起送价。
 */
@RestController
@RequestMapping("/api/delivery-zones")
public class DeliveryZoneController {

    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;

    /** 全部配送区域（运费/起送价/冷链支持） */
    @GetMapping
    public Result<List<DeliveryZone>> list() {
        return Result.success(deliveryZoneMapper.selectList(null));
    }
}
