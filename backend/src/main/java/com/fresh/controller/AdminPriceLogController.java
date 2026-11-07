package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.dto.PriceLogVO;
import com.fresh.entity.Product;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.ProductPriceAuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台管理端：商品价格变更记录（P0-3 管理侧入口）。
 *
 * <ul>
 *   <li>GET /api/admin/products?keyword=&limit=：价格记录页选品（含下架商品）；</li>
 *   <li>GET /api/admin/products/{id}/price-logs：任意商品的改价历史，含毛利告警码回算。</li>
 * </ul>
 *
 * <p>权限口径：本控制器整体 {@code @RequireRole(ADMIN)}；商家侧
 * {@code /api/merchant/products/{id}/price-logs} 的「只能看本店商品」隔离保持不变。</p>
 */
@RestController
@RequestMapping("/api/admin/products")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看价格变更记录")
public class AdminPriceLogController {

    @Autowired
    private ProductPriceAuditService productPriceAuditService;

    @Autowired
    private ProductMapper productMapper;

    /** 商品搜索：供价格记录页按名称选品，不受上下架状态限制 */
    @GetMapping
    public Result<List<Map<String, Object>>> search(@RequestParam(required = false) String keyword,
                                                    @RequestParam(defaultValue = "20") int limit) {
        int size = Math.min(Math.max(limit, 1), 50);
        LambdaQueryWrapper<Product> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(Product::getName, keyword.trim());
        }
        wrapper.orderByDesc(Product::getId).last("limit " + size);
        List<Map<String, Object>> rows = productMapper.selectList(wrapper).stream().map(p -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", p.getId());
            row.put("name", p.getName());
            row.put("price", p.getPrice());
            row.put("status", p.getStatus());
            row.put("merchantId", p.getMerchantId());
            row.put("mainImage", p.getMainImage());
            return row;
        }).toList();
        return Result.success(rows);
    }

    /** 任意商品的改价历史（limit 上限 200） */
    @GetMapping("/{id}/price-logs")
    public Result<List<PriceLogVO>> priceLogs(@PathVariable Long id,
                                              @RequestParam(defaultValue = "50") int limit) {
        return Result.success(productPriceAuditService.listForAdmin(id, limit));
    }
}
