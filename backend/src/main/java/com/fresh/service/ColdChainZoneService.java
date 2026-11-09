package com.fresh.service;

import com.fresh.common.RegionConsistency;
import com.fresh.entity.DeliveryZone;
import com.fresh.mapper.DeliveryZoneMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 冷链配送区域判定：按「城市 + 区县」对照 delivery_zone，不再采信用户勾选。
 *
 * <p>判定顺序：
 * <ol>
 *   <li>结构化区县：命中 delivery_zone.district（多个用英文逗号分隔）的行，判定标记 legacy=false；</li>
 *   <li>文本兼容回退：district 为空的存量行仍按 zone_name 中文描述匹配（含 ALIASES 展开），标记 legacy=true。</li>
 * </ol>
 * 命中某个区域后，该区域的 cold_chain_supported 决定是否冷链覆盖；
 * 未命中任何区域按「不覆盖」处理（fail-closed，宁可不让下单也不承诺送不到的地方）。
 * 注意与温控用的 {@link ColdChainService} 无关。
 */
@Service
public class ColdChainZoneService {

    /** 存量文本区域里概括写法的展开表（新数据请直接维护 district，不再新增别名） */
    private static final Map<String, List<String>> ALIASES = Map.of(
            "五城区", List.of("锦江区", "青羊区", "金牛区", "武侯区", "成华区"),
            "高新", List.of("高新区"));

    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;

    /** 判定结果：covered=是否冷链覆盖，zoneName=命中的配送区域，reason=给用户看的一句话，legacy=是否靠文本回退命中 */
    public record Coverage(boolean covered, String zoneName, String reason, String city, String district,
                           boolean legacy) {
    }

    /**
     * 带省份一致性校验：省与市矛盾时直接判不覆盖，避免「北京市 + 成都双流」仍报成都近郊覆盖。
     * 与镜像 GET /api/addresses/cold-chain?province=&city=&district= 同口径。
     */
    public Coverage evaluate(String province, String city, String district) {
        if (RegionConsistency.conflict(province, city)) {
            String c = normCity(city);
            String d = district == null ? "" : district.trim();
            return new Coverage(false, "", RegionConsistency.conflictMessage(province, city), c, d, false);
        }
        return evaluate(city, district);
    }

    public Coverage evaluate(String city, String district) {
        String c = normCity(city);
        String d = district == null ? "" : district.trim();
        if (c.isEmpty()) {
            return new Coverage(false, "", "请先选择城市", c, d, false);
        }
        List<DeliveryZone> zones = deliveryZoneMapper.selectList(null);
        boolean cityHit = zones.stream().anyMatch((z) -> c.equals(normCity(z.getCity())));
        if (!cityHit) {
            return new Coverage(false, "", "该城市暂不在配送范围内", c, d, false);
        }
        if (d.isEmpty()) {
            return new Coverage(false, "", "请先填写区/县", c, d, false);
        }
        // 1) 结构化区县优先：同一区县被多行覆盖时按表顺序取第一条
        for (DeliveryZone zone : zones) {
            if (!c.equals(normCity(zone.getCity())) || !structuredCoversDistrict(zone, d)) {
                continue;
            }
            return hit(zone, false, c, d);
        }
        // 2) 存量文本回退：只有未配置 district 的行才解析 zone_name，避免结构化行被名称误命中
        for (DeliveryZone zone : zones) {
            if (!c.equals(normCity(zone.getCity())) || isStructured(zone) || !zoneCoversDistrict(zone, d)) {
                continue;
            }
            return hit(zone, true, c, d);
        }
        return new Coverage(false, "", "该区县暂无冷链配送覆盖", c, d, false);
    }

    private static Coverage hit(DeliveryZone zone, boolean legacy, String city, String district) {
        boolean cold = Integer.valueOf(1).equals(zone.getColdChainSupported());
        return new Coverage(cold, zone.getZoneName(),
                cold ? "该区域支持冷链配送" : "该区域不支持冷链配送", city, district, legacy);
    }

    /** 同一城市里覆盖该区县的所有区域名（结构化命中优先，无结构化命中时返回文本命中；重叠时判定取列表第一条） */
    public List<String> matchingZoneNames(String city, String district) {
        String c = normCity(city);
        String d = district == null ? "" : district.trim();
        if (c.isEmpty() || d.isEmpty()) {
            return List.of();
        }
        List<DeliveryZone> zones = deliveryZoneMapper.selectList(null);
        List<String> structured = new ArrayList<>();
        List<String> legacy = new ArrayList<>();
        for (DeliveryZone zone : zones) {
            if (!c.equals(normCity(zone.getCity()))) {
                continue;
            }
            if (isStructured(zone)) {
                if (structuredCoversDistrict(zone, d)) {
                    structured.add(zone.getZoneName());
                }
            } else if (zoneCoversDistrict(zone, d)) {
                legacy.add(zone.getZoneName());
            }
        }
        return structured.isEmpty() ? legacy : structured;
    }

    /** 该行是否已配置结构化区县（district 非空） */
    public static boolean isStructured(DeliveryZone zone) {
        return zone.getDistrict() != null && !zone.getDistrict().isBlank();
    }

    /** 结构化区县匹配：district 按英文逗号（兼容中文逗号、顿号、斜杠、分号、空白）拆分后逐个比较 */
    static boolean structuredCoversDistrict(DeliveryZone zone, String district) {
        if (!isStructured(zone)) {
            return false;
        }
        String target = normDistrict(district);
        if (target.isEmpty()) {
            return false;
        }
        for (String token : zone.getDistrict().split("[,，、/;；\\s]+")) {
            String candidate = normDistrict(token);
            if (!candidate.isEmpty() && candidate.equals(target)) {
                return true;
            }
        }
        return false;
    }

    /** 存量文本匹配：zone_name 含区县简称，或命中 ALIASES 概括写法 */
    static boolean zoneCoversDistrict(DeliveryZone zone, String district) {
        String name = zone.getZoneName() == null ? "" : zone.getZoneName();
        String shortName = district.replaceAll("[区县市]$", "");
        if (!shortName.isEmpty() && name.contains(shortName)) {
            return true;
        }
        for (Map.Entry<String, List<String>> e : ALIASES.entrySet()) {
            if (name.contains(e.getKey()) && e.getValue().contains(district)) {
                return true;
            }
        }
        return false;
    }

    /** 区县归一：去空白、去末尾通名（区/县/市），天府新区与天府新两种写法可互相命中 */
    private static String normDistrict(String s) {
        return s == null ? "" : s.trim().replaceAll("[区县市]$", "");
    }

    private static String normCity(String s) {
        return s == null ? "" : s.trim().replaceAll("市$", "");
    }
}
