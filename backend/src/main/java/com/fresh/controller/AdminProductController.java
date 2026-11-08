package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;
import com.fresh.entity.Product;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.OpsAuditService;
import com.fresh.service.ProductService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台管理端：商品管理。
 *
 * <ul>
 *   <li>GET /api/admin/products/page：全平台商品分页（含下架），支持关键词/商家/分类/状态与排序；</li>
 *   <li>PUT /api/admin/products/{id}/status：平台上下架，复用商品服务的状态变更实现并写操作审计。</li>
 * </ul>
 *
 * <p>与价格记录接口（{@link AdminPriceLogController}）共用 /api/admin/products 前缀，路径互不重叠。</p>
 */
@RestController
@RequestMapping("/api/admin/products")
@RequireRole(value = "ADMIN", message = "仅平台管理员可管理商品")
public class AdminProductController {

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private OpsAuditService opsAuditService;

    /** 全平台商品分页：默认按 id 倒序；sort 支持 sales / price_asc / price_desc / new */
    @GetMapping("/page")
    public Result<Page<ProductVO>> page(ProductPageQuery query) {
        return Result.success(productService.adminPage(query));
    }

    /**
     * 平台上下架：下架不拦截在途订单（照常履约），返回在途订单数供前端提示。
     */
    @PutMapping("/{id}/status")
    public Result<Map<String, Object>> setStatus(@PathVariable Long id,
                                                 @RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("status");
        Integer status;
        try {
            status = raw == null ? null : Integer.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new com.fresh.common.BizException("status 仅支持 1（上架）/ 0（下架）");
        }
        Product product = productMapper.selectById(id);
        if (product == null) {
            throw new com.fresh.common.BizException(404, "商品不存在");
        }
        int beforeStatus = product.getStatus() == null ? -1 : product.getStatus();
        int inTransitOrders = productService.updateStatus(id, status);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", beforeStatus);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", status);
        opsAuditService.record("PRODUCT_STATUS_CHANGE", "product#" + id, UserContext.getUserId(),
                before, after,
                Integer.valueOf(1).equals(status) ? "平台上架商品" : "平台下架商品",
                product.getName());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", id);
        data.put("status", status);
        data.put("inTransitOrders", inTransitOrders);
        return Result.success(data);
    }
}
