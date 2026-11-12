package com.fresh.controller;

import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UploadGuard;
import com.fresh.common.UserContext;
import com.fresh.service.image.ProductImageService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

/**
 * 商家商品图修图接口。
 *
 * <p>主链路（实拍图修图）：</p>
 * <pre>
 * POST /api/products/image/enhance
 *   multipart: file（可选，直接传图）/ productId（可选，使用商品现有实拍图）
 *              background=SCENE|WHITE|COLOR|TEMPLATE, color=#RRGGBB, category=可选场景键
 * </pre>
 * <p>辅助链路（无实拍图才允许）：{@code POST /api/products/image/generate}</p>
 */
@RestController
@RequestMapping("/api/products/image")
@RequireRole(value = {"MERCHANT", "ADMIN"}, message = "仅商家或管理员可修商品图")
public class ProductImageController {

    private static final long MAX_SIZE = 12L * 1024 * 1024;

    @Autowired
    private ProductImageService productImageService;
    @Autowired
    private UploadGuard uploadGuard;

    /** 一键修图：抠主体 → 换背景/场景 → 修光色 → 多比例多尺寸 */
    @PostMapping("/enhance")
    public Result<ProductImageService.ImgResult> enhance(
            @RequestParam(value = "productId", required = false) Long productId,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "background", defaultValue = "SCENE") String background,
            @RequestParam(value = "color", required = false) String color,
            @RequestParam(value = "category", required = false) String category) {
        if (!uploadGuard.allow(UserContext.getUserId(), "product-image-enhance")) {
            return Result.error("操作过于频繁，请 1 分钟后再试");
        }
        if ((file == null || file.isEmpty()) && productId == null) {
            return Result.error("请上传实拍图，或指定商品 id");
        }
        if (file != null && !file.isEmpty() && file.getSize() > MAX_SIZE) {
            return Result.error("图片不能超过 12MB");
        }
        byte[] input = null;
        if (file != null && !file.isEmpty()) {
            try {
                input = file.getBytes();
            } catch (IOException e) {
                return Result.error("图片读取失败，请重试");
            }
        }
        return Result.success(productImageService.enhance(
                UserContext.getUserId(), UserContext.getRole(), productId, input,
                background, color, category));
    }

    /** 文生图辅助路径：仅商品没有任何实拍图时使用 */
    @PostMapping("/generate")
    public Result<ProductImageService.ImgResult> generate(@RequestBody @Valid GenerateForm form) {
        if (!uploadGuard.allow(UserContext.getUserId(), "product-image-generate")) {
            return Result.error("操作过于频繁，请 1 分钟后再试");
        }
        return Result.success(productImageService.generate(
                UserContext.getUserId(), UserContext.getRole(), form.getProductId(),
                form.getName(), form.getCategory(), form.getSellingPoints()));
    }

    /** Provider/模型状态：本地 rembg 是否可用、云端能力开关 */
    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        return Result.success(productImageService.status());
    }

    @Data
    public static class GenerateForm {
        @NotNull(message = "商品不能为空")
        private Long productId;
        /** 商品名（缺省取商品表 name） */
        private String name;
        private String category;
        private String sellingPoints;
    }
}
