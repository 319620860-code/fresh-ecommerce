package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.TemperatureRecord;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.impl.ColdChainServiceImpl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 冷链温控接口（论文「不足与展望」4.3：多温区 + IoT 全程温控 + 超温拦截）。
 * 商家/平台管理员可查看商品温度追溯、温区选项，并可演示「超温拦截」。
 */
@RestController
@RequestMapping("/api/cold-chain")
@RequireRole(value = {"MERCHANT", "ADMIN"}, message = "仅商家或平台管理员可管理冷链温控")
public class ColdChainController {

    @Autowired
    private ColdChainService coldChainService;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;

    /** 某商品最近温度记录（全程温控追溯） */
    @GetMapping("/temperature")
    public Result<List<TemperatureRecord>> temperature(@RequestParam Long productId) {
        Merchant m = resolveMerchant();
        Product p = productMapper.selectById(productId);
        if (p == null || !m.getId().equals(p.getMerchantId())) {
            throw new BizException("无权查看该商品温控记录");
        }
        return Result.success(coldChainService.recent(productId, 20));
    }

    /** 温区选项（前端商品表单下拉用） */
    @GetMapping("/zones")
    public Result<List<String>> zones() {
        return Result.success(ColdChainServiceImpl.zoneOptions());
    }

    /** 演示：为某冷链商品注入一次超温记录，使下次发货被拦截 */
    @PostMapping("/simulate-breach")
    public Result<Map<String, Object>> simulateBreach(@RequestParam Long productId) {
        Merchant m = resolveMerchant();
        Product p = productMapper.selectById(productId);
        if (p == null || !m.getId().equals(p.getMerchantId())) {
            throw new BizException("无权操作该商品");
        }
        coldChainService.injectBreach(productId);
        return Result.success(Map.of("productId", productId, "result", "已注入超温记录，下次发货将被冷链拦截"));
    }

    private Merchant resolveMerchant() {
        Merchant m = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, UserContext.getUserId()).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核");
        }
        return m;
    }
}
