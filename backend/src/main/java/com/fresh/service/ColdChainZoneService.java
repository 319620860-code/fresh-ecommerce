package com.fresh.service;

import com.fresh.entity.DeliveryZone;
import com.fresh.mapper.DeliveryZoneMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 冷链配送区域判定：按「城市 + 区县」对照 delivery_zone，不再采信用户勾选。
 *
 * <p>区域表的 zone_name 是中文描述，区县名单有两种写法：逐个列名（成都市近郊（双流/温江/郫都）、
 * 北京市朝阳区），或概括写法（成都市主城区（五城区+高新），需要 ALIASES 展开）。
 * 命中某个区域的区县名单后，该区域的 cold_chain_supported 决定是否冷链覆盖；
 * 未命中任何区域按「不覆盖」处理（fail-closed，宁可不让下单也不承诺送不到的地方）。
 * 与镜像侧 web-preview/lib/delivery.js 同口径。注意与温控用的 {@link ColdChainService} 无关。
 */
@Service
public class ColdChainZoneService {

    private static final Map<String, List<String>> ALIASES = Map.of(
            "五城区", List.of("锦江区", "青羊区", "金牛区", "武侯区", "成华区"),
            "高新", List.of("高新区"));

    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;

    /** 判定结果：covered=是否冷链覆盖，zoneName=命中的配送区域，reason=给用户看的一句话 */
    public record Coverage(boolean covered, String zoneName, String reason, String city, String district) {
    }

    public Coverage evaluate(String city, String district) {
        String c = normCity(city);
        String d = district == null ? "" : district.trim();
        if (c.isEmpty()) {
            return new Coverage(false, "", "请先选择城市", c, d);
        }
        List<DeliveryZone> zones = deliveryZoneMapper.selectList(null);
        boolean cityHit = zones.stream().anyMatch((z) -> c.equals(normCity(z.getCity())));
        if (!cityHit) {
            return new Coverage(false, "", "该城市暂不在配送范围内", c, d);
        }
        if (d.isEmpty()) {
            return new Coverage(false, "", "请先填写区/县", c, d);
        }
        for (DeliveryZone zone : zones) {
            if (!c.equals(normCity(zone.getCity())) || !zoneCoversDistrict(zone, d)) {
                continue;
            }
            boolean cold = Integer.valueOf(1).equals(zone.getColdChainSupported());
            return new Coverage(cold, zone.getZoneName(),
                    cold ? "该区域支持冷链配送" : "该区域不支持冷链配送", c, d);
        }
        return new Coverage(false, "", "该区县暂无冷链配送覆盖", c, d);
    }

    /** 同一城市里覆盖该区县的所有区域名（重叠时判定按表顺序取第一条，返回给后台提示） */
    public List<String> matchingZoneNames(String city, String district) {
        String c = normCity(city);
        String d = district == null ? "" : district.trim();
        if (c.isEmpty() || d.isEmpty()) {
            return List.of();
        }
        return deliveryZoneMapper.selectList(null).stream()
                .filter((z) -> c.equals(normCity(z.getCity())))
                .filter((z) -> zoneCoversDistrict(z, d))
                .map(DeliveryZone::getZoneName)
                .collect(java.util.stream.Collectors.toList());
    }

    static boolean zoneCoversDistrict(DeliveryZone zone, String district) {
        String name = zone.getZoneName() == null ? "" : zone.getZoneName();
        String shortName = district.replaceAll("[区县]$", "");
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

    private static String normCity(String s) {
        return s == null ? "" : s.trim().replaceAll("市$", "");
    }
}
