package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.algorithm.StoreHoursRules;
import com.fresh.common.Result;
import com.fresh.dto.ShopHoursVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantPromo;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantPromoMapper;
import com.fresh.service.MerchantPromoService;
import com.fresh.service.StoreHoursService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 公开店铺接口（无需登录）。
 *
 * <p>品牌馆只暴露过审店铺的名称/Logo/简介，不含联系人、地址、余额等经营字段。</p>
 */
@RestController
@RequestMapping("/api/public")
public class PublicShopController {

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private MerchantPromoMapper merchantPromoMapper;

    @Autowired
    private MerchantPromoService merchantPromoService;

    @Autowired
    private StoreHoursService storeHoursService;

    /**
     * 品牌馆商家列表：过审店铺均可展示，未配置宣传素材时由前端使用默认素材。
     * 仅补充营业时段文案与到店状态，不暴露联系人、详细地址等经营字段。
     */
    @GetMapping("/promo-shops")
    public Result<List<Map<String, Object>>> promoShops() {
        List<Merchant> merchants = merchantMapper.selectList(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getAuditStatus, "APPROVED")
                .orderByAsc(Merchant::getId));
        Map<Long, MerchantPromo> promos = new HashMap<>();
        for (MerchantPromo p : merchantPromoMapper.selectList(null)) {
            promos.put(p.getMerchantId(), p);
        }
        LocalTime now = storeHoursService.now();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Merchant m : merchants) {
            Map<String, Object> row = new LinkedHashMap<>();
            MerchantPromo p = promos.get(m.getId());
            row.put("id", m.getId());
            row.put("shopName", m.getShopName());
            row.put("logo", m.getLogo());
            row.put("description", m.getDescription());
            row.put("storeFormat", m.getStoreFormat());
            row.put("onlineHoursText", StoreHoursRules.hoursText(m.getBusinessStart(), m.getBusinessEnd()));
            row.put("offlineHoursText", StoreHoursRules.hoursText(m.getOfflineStart(), m.getOfflineEnd()));
            row.put("offlineOpen", StoreHoursRules.openStatus(m.getOfflineStart(), m.getOfflineEnd(), now));
            row.put("hasPromo", true);
            row.put("personalized", p != null && (p.getLink() != null || p.getQrFile() != null));
            list.add(row);
        }
        return Result.success(list);
    }

    /**
     * 到店场景查询：门店地址 + 线上/线下双时段 + 到店营业状态（服务端校时）。
     * 线下时段未配置时 offlineHoursText 固定为「以门店公告为准」，不回退线上时段。
     */
    @GetMapping("/shops/{id}/hours")
    public Result<ShopHoursVO> shopHours(@PathVariable("id") Long id) {
        return Result.success(storeHoursService.shopHours(id));
    }

    /** 宣传页页尾二维码（公开分享页使用，商家在后台上传）；未配置返回 404 */
    @GetMapping("/promo-qr")
    public ResponseEntity<byte[]> promoQr(@RequestParam(value = "shop", required = false) Long shop) {
        return servePromoFile(merchantPromoService.findQr(shop));
    }

    /** 宣传页自定义图片（首屏主视觉 / 品类格）；未配置返回 404 */
    @GetMapping("/promo-img")
    public ResponseEntity<byte[]> promoImg(@RequestParam(value = "shop", required = false) Long shop,
                                           @RequestParam(value = "slot", required = false) String slot) {
        return servePromoFile(merchantPromoService.findImg(shop, slot));
    }

    private ResponseEntity<byte[]> servePromoFile(MerchantPromoService.PromoFile file) {
        if (file == null) {
            return ResponseEntity.notFound().build();
        }
        try {
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(file.contentType()))
                    .cacheControl(CacheControl.noStore())
                    .body(Files.readAllBytes(file.path()));
        } catch (IOException e) {
            return ResponseEntity.notFound().build();
        }
    }
}
