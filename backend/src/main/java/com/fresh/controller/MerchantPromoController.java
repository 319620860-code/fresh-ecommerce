package com.fresh.controller;

import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.service.MerchantPromoService;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 商家店铺宣传页配置：进店链接、页尾二维码与分槽宣传图。
 */
@RestController
@RequestMapping("/api/merchant/promo-settings")
@RequireRole(value = "MERCHANT", message = "仅商家可配置店铺宣传页")
public class MerchantPromoController {

    @Autowired
    private MerchantPromoService promoService;

    @GetMapping
    public Result<Map<String, Object>> getSettings() {
        return Result.success(promoService.getSettings(UserContext.getUserId()));
    }

    @PutMapping
    public Result<Map<String, Object>> saveLink(@RequestBody(required = false) PromoLinkForm form) {
        return Result.success(promoService.saveLink(UserContext.getUserId(), form == null ? null : form.getLink()));
    }

    @PostMapping("/qr")
    public Result<Map<String, Object>> uploadQr(@RequestParam("file") MultipartFile file) {
        return Result.success(promoService.uploadQr(UserContext.getUserId(), file));
    }

    @DeleteMapping("/qr")
    public Result<Map<String, Object>> clearQr() {
        return Result.success(promoService.clearQr(UserContext.getUserId()));
    }

    @PostMapping("/img")
    public Result<Map<String, Object>> uploadImg(@RequestParam("slot") String slot,
                                                 @RequestParam("file") MultipartFile file) {
        return Result.success(promoService.uploadImg(UserContext.getUserId(), slot, file));
    }

    @DeleteMapping("/img")
    public Result<Map<String, Object>> clearImg(@RequestParam("slot") String slot) {
        return Result.success(promoService.clearImg(UserContext.getUserId(), slot));
    }

    @Data
    public static class PromoLinkForm {
        private String link;
    }
}
