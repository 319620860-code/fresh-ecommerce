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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 配送区域管理（平台后台）：维护覆盖省份/城市/区县、冷链与半小时达、运费与起送价。
 *
 * <p>判定口径：下单时按收货地址的城市 + 区县命中区域，命中不到直接拒绝（见 ColdChainZoneService 与订单下单校验）。
 * 区县优先走结构化字段 delivery_zone.district（多个用英文逗号分隔），新增区县只需在此维护数据，不需要改代码；
 * district 为空的存量行继续按 zone_name 文本匹配（legacy 回退），可在编辑时补录结构化区县完成迁移。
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
        // legacy=true 表示命中靠 zone_name 文本回退（该行未配置结构化区县）
        data.put("legacy", coverage.legacy());
        // 多条区域覆盖同一区县时判定按表顺序取第一条，命中列表一并返回，避免管理员被静默误导
        data.put("matches", coldChainZoneService.matchingZoneNames(city, district));
        return Result.success(data);
    }

    /** 区域列表：可按城市模糊筛选；source=STRUCTURED 只看结构化区县行，LEGACY 只看待迁移的文本行 */
    @GetMapping
    public Result<List<DeliveryZone>> list(@RequestParam(required = false) String city,
                                          @RequestParam(required = false) String source) {
        LambdaQueryWrapper<DeliveryZone> query = new LambdaQueryWrapper<>();
        if (city != null && !city.isBlank()) {
            query.like(DeliveryZone::getCity, city.trim());
        }
        if ("STRUCTURED".equalsIgnoreCase(source)) {
            query.isNotNull(DeliveryZone::getDistrict).ne(DeliveryZone::getDistrict, "");
        } else if ("LEGACY".equalsIgnoreCase(source)) {
            query.and(w -> w.isNull(DeliveryZone::getDistrict).or().eq(DeliveryZone::getDistrict, ""));
        }
        query.orderByAsc(DeliveryZone::getId);
        return Result.success(deliveryZoneMapper.selectList(query));
    }

    @PostMapping
    public Result<DeliveryZone> add(@RequestBody ZoneForm form) {
        DeliveryZone zone = build(form, null);
        deliveryZoneMapper.insert(zone);
        return Result.success(zone);
    }

    /** 批量导入：一次提交多行「城市 + 区县」，任一行校验失败整批不写入 */
    @PostMapping("/batch")
    @Transactional
    public Result<Map<String, Object>> batchImport(@RequestBody List<ZoneForm> forms) {
        if (forms == null || forms.isEmpty()) {
            throw new BizException("请至少提交一行配送区域");
        }
        if (forms.size() > 200) {
            throw new BizException("单次最多导入 200 行");
        }
        List<DeliveryZone> built = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < forms.size(); i++) {
            DeliveryZone zone;
            try {
                zone = build(forms.get(i), null);
            } catch (BizException e) {
                throw new BizException("第 " + (i + 1) + " 行：" + e.getMessage());
            }
            String key = zone.getCity() + "|" + (zone.getDistrict() == null ? "NAME|" + zone.getZoneName()
                    : "D|" + zone.getDistrict());
            if (!seen.add(key)) {
                throw new BizException("第 " + (i + 1) + " 行：与前面行重复（同城市同区县）");
            }
            built.add(zone);
        }
        for (DeliveryZone zone : built) {
            deliveryZoneMapper.insert(zone);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", built.size());
        data.put("zones", built);
        return Result.success(data);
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
        String province = form.getProvince() == null ? "" : form.getProvince().trim();
        String zoneName = form.getZoneName() == null ? "" : form.getZoneName().trim();
        // 区县统一成英文逗号分隔，便于 SQL 审计与唯一键判重
        String district = form.getDistrict() == null ? "" : form.getDistrict()
                .replaceAll("[,，、/;；\\s]+", ",").replaceAll("^,|,$", "");
        if (city.isEmpty()) {
            throw new BizException("请填写城市");
        }
        if (province.length() > 50) {
            throw new BizException("省份不超过 50 字");
        }
        if (district.length() > 200) {
            throw new BizException("区县列表不超过 200 字");
        }
        if (zoneName.isEmpty()) {
            if (district.isEmpty()) {
                throw new BizException("请填写区域名称，或至少填写一个区县（名称将自动生成）");
            }
            zoneName = city + "（" + district.replace(",", "/") + "）";
        }
        if (zoneName.length() > 40) {
            throw new BizException("区域名称不超过 40 字，请精简区县列表或手工填写区域名称");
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
        if (!district.isEmpty()) {
            LambdaQueryWrapper<DeliveryZone> dupDistrict = new LambdaQueryWrapper<DeliveryZone>()
                    .eq(DeliveryZone::getCity, city)
                    .eq(DeliveryZone::getDistrict, district);
            if (selfId != null) {
                dupDistrict.ne(DeliveryZone::getId, selfId);
            }
            if (deliveryZoneMapper.selectCount(dupDistrict) > 0) {
                throw new BizException("该城市下已存在相同区县配置");
            }
        }
        DeliveryZone zone = new DeliveryZone();
        zone.setCity(city);
        zone.setProvince(province.isEmpty() ? null : province);
        zone.setDistrict(district.isEmpty() ? null : district);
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
        private String province;
        /** 覆盖区县，多个用逗号分隔（如：双流区,温江区）；留空则沿用 zone_name 文本匹配 */
        private String district;
        /** 区域名称，留空且填了区县时自动生成 */
        private String zoneName;
        /** 1=支持冷链 0=不支持 */
        private Integer coldChainSupported;
        /** 1=支持半小时达 0=不支持 */
        private Integer halfHourSupported;
        private BigDecimal deliveryFee;
        private BigDecimal minOrderAmount;
    }
}
