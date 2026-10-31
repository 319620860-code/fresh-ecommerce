package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.entity.DeliveryZone;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.service.ColdChainZoneService;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配送区域管理（平台后台）：维护覆盖城市/区县、冷链与半小时达、运费与起送价。
 *
 * <p>区域表是「能不能送、能不能冷链」的唯一依据：下单时按收货地址的城市+区县命中区域，
 * 命中不到直接拒绝（见 ColdChainZoneService 与订单下单校验），所以这里的新增/删除会直接影响可下单范围。
 * 区域名称里要逐个写出覆盖的区县（如：成都市近郊（双流/温江/郫都）），冷链判定按名称里的区县匹配。
 */
@RestController
@RequestMapping("/api/admin/delivery-zones")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问该模块")
public class AdminDeliveryZoneController {

    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;

    @Autowired
    private ColdChainZoneService coldChainZoneService;

    /** 覆盖检查：输入城市 + 区县，看当前区域表判成什么（新建区域后自检用） */
    @GetMapping("/check")
    public Result<Map<String, Object>> check(@RequestParam(required = false) String city,
                                             @RequestParam(required = false) String district) {
        ColdChainZoneService.Coverage coverage = coldChainZoneService.evaluate(city, district);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("covered", coverage.covered());
        data.put("zoneName", coverage.zoneName());
        data.put("reason", coverage.reason());
        data.put("city", coverage.city());
        data.put("district", coverage.district());
        // 多条区域覆盖同一区县时判定按表顺序取第一条，命中列表一并返回，避免管理员被静默误导
        data.put("matches", coldChainZoneService.matchingZoneNames(city, district));
        return Result.success(data);
    }

    @GetMapping
    public Result<List<DeliveryZone>> list() {
        return Result.success(deliveryZoneMapper.selectList(null));
    }

    @PostMapping
    public Result<DeliveryZone> add(@RequestBody ZoneForm form) {
        DeliveryZone zone = build(form, null);
        deliveryZoneMapper.insert(zone);
        return Result.success(zone);
    }

    @PutMapping("/{id}")
    public Result<DeliveryZone> update(@PathVariable Long id, @RequestBody ZoneForm form) {
        DeliveryZone exist = deliveryZoneMapper.selectById(id);
        if (exist == null) {
            throw new BizException("配送区域不存在");
        }
        DeliveryZone zone = build(form, id);
        zone.setId(id);
        deliveryZoneMapper.updateById(zone);
        return Result.success(zone);
    }

    @DeleteMapping("/{id}")
    public Result<Void> remove(@PathVariable Long id) {
        if (deliveryZoneMapper.selectById(id) == null) {
            throw new BizException("配送区域不存在");
        }
        // 下单时「地址不在任何配送区域」会被直接拒绝，全删光等于把全站订单挡住
        Long count = deliveryZoneMapper.selectCount(null);
        if (count == null || count <= 1) {
            throw new BizException("至少保留一条配送区域");
        }
        deliveryZoneMapper.deleteById(id);
        return Result.success();
    }

    private DeliveryZone build(ZoneForm form, Long selfId) {
        String city = form.getCity() == null ? "" : form.getCity().trim();
        String zoneName = form.getZoneName() == null ? "" : form.getZoneName().trim();
        if (city.isEmpty()) {
            throw new BizException("请填写城市");
        }
        if (zoneName.isEmpty()) {
            throw new BizException("请填写区域名称");
        }
        if (zoneName.length() > 40) {
            throw new BizException("区域名称不超过 40 字");
        }
        checkMoney(form.getDeliveryFee(), "配送费");
        checkMoney(form.getMinOrderAmount(), "起送价");
        LambdaQueryWrapper<DeliveryZone> dup = new LambdaQueryWrapper<DeliveryZone>()
                .eq(DeliveryZone::getZoneName, zoneName);
        if (selfId != null) {
            dup.ne(DeliveryZone::getId, selfId);
        }
        if (deliveryZoneMapper.selectCount(dup) > 0) {
            throw new BizException("同名区域已存在");
        }
        DeliveryZone zone = new DeliveryZone();
        zone.setCity(city);
        zone.setZoneName(zoneName);
        zone.setColdChainSupported(Integer.valueOf(1).equals(form.getColdChainSupported()) ? 1 : 0);
        zone.setHalfHourSupported(Integer.valueOf(1).equals(form.getHalfHourSupported()) ? 1 : 0);
        zone.setDeliveryFee(form.getDeliveryFee() == null ? BigDecimal.ZERO : form.getDeliveryFee().setScale(2, RoundingMode.HALF_UP));
        zone.setMinOrderAmount(form.getMinOrderAmount() == null ? BigDecimal.ZERO : form.getMinOrderAmount().setScale(2, RoundingMode.HALF_UP));
        return zone;
    }

    private static void checkMoney(BigDecimal value, String label) {
        if (value != null && value.signum() < 0) {
            throw new BizException(label + "必须是不小于 0 的数字");
        }
    }

    @Data
    public static class ZoneForm {
        private String city;
        private String zoneName;
        /** 1=支持冷链 0=不支持 */
        private Integer coldChainSupported;
        /** 1=支持半小时达 0=不支持 */
        private Integer halfHourSupported;
        private BigDecimal deliveryFee;
        private BigDecimal minOrderAmount;
    }
}
