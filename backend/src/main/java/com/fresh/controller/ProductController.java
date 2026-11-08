package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.ProductDetailVO;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;
import com.fresh.dto.TemperaturePointVO;
import com.fresh.service.ProductCompareService;
import com.fresh.service.ProductService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 商品接口（列表/详情/热销公开访问；后续购物车、下单等需登录接口另行保护）。
 */
@RestController
@RequestMapping("/api/products")
public class ProductController {

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductCompareService productCompareService;

    /** 扫码购：按条码取商品概要（公开） */
    @GetMapping("/scan")
    public Result<Map<String, Object>> scan(@RequestParam String code) {
        return Result.success(productService.scan(code));
    }

    /** 商品参数对比（2-4 件，公开）：按列返回商品、按行返回参数并标记差异 */
    @GetMapping("/compare")
    public Result<Map<String, Object>> compare(@RequestParam String ids) {
        return Result.success(productCompareService.compare(ids));
    }

    /**
     * 分页查询商品。
     *
     * @param categoryId     分类 ID（可选）
     * @param keyword        关键词（可选）
     * @param merchantId     商家 ID（可选，宣传页导流进店只看该店商品）
     * @param freshnessLevel 新鲜度分级 FRESH/COLD/FROZEN（可选）
     * @param coldChain      仅看冷链商品（可选）
     * @param discount       仅看临期折扣商品（可选）
     * @param sort           sales/price_asc/price_desc/new（可选，默认综合）
     */
    @GetMapping
    public Result<Page<ProductVO>> page(
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) String freshnessLevel,
            @RequestParam(required = false) Boolean coldChain,
            @RequestParam(required = false) Boolean discount,
            @RequestParam(required = false) String servingTag,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "1") Long page,
            @RequestParam(defaultValue = "12") Long size) {
        ProductPageQuery query = new ProductPageQuery();
        query.setCategoryId(categoryId);
        query.setKeyword(keyword);
        query.setMerchantId(merchantId);
        query.setFreshnessLevel(freshnessLevel);
        query.setColdChain(coldChain);
        query.setDiscount(discount);
        query.setServingTag(servingTag);
        query.setSort(sort);
        query.setPage(page);
        query.setSize(size);
        return Result.success(productService.page(query));
    }

    /**
     * 商品详情。
     *
     * @param specId 可选：指定规格。传入失效/不属于该商品的规格时返回 code=409，
     *               明确拒绝而不是回落商品基础价。
     */
    @GetMapping("/{id}")
    public Result<ProductDetailVO> detail(
            @PathVariable Long id,
            @RequestParam(required = false) Long specId) {
        return Result.success(productService.detail(id, specId));
    }

    /**
     * 冷链温控曲线（D3 品质可视化）：该商品最近 limit 条温控采样（时间正序），
     * 每条附温区合规区间与是否合规，结算页可据此做超温前置提示。
     * 仅上架的冷链商品可查，非冷链商品返回空列表。
     */
    @GetMapping("/{id}/cold-chain")
    public Result<List<TemperaturePointVO>> coldChain(
            @PathVariable Long id, @RequestParam(defaultValue = "24") int limit) {
        return Result.success(productService.coldChainRecords(id, Math.min(Math.max(limit, 1), 50)));
    }

    /** 登记到货提醒（温控异常/缺货时使用）：恢复供应后站内信通知，幂等 */
    @PostMapping("/{id}/arrival-reminder")
    public Result<Void> arrivalReminder(@PathVariable Long id) {
        productService.arrivalReminder(UserContext.getUserId(), id);
        return Result.success(null);
    }

    /** 热销榜 */
    @GetMapping("/hot")
    public Result<List<ProductVO>> hot(@RequestParam(defaultValue = "8") int limit) {
        return Result.success(productService.hotList(limit));
    }

    /**
     * 智能推荐。
     *
     * <ul>
     *   <li>公开可访问；带 token 时按用户购物车/历史订单的品类偏好做个性化加权；</li>
     *   <li>传 productId（种子商品）→ 详情页「相似推荐」；不传 → 首页「猜你喜欢」。</li>
     * </ul>
     */
    @GetMapping("/recommend")
    public Result<List<ProductVO>> recommend(
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(defaultValue = "8") int limit) {
        return Result.success(productService.recommend(UserContext.getUserId(), productId, categoryId, limit));
    }

    /**
     * 搜索同义词建议：用户输入无结果时，返回同组别名作为「你是不是想找」建议。
     * 例如输入「番茄」→ ["西红柿", "洋柿子"]。无同义词时返回空列表。
     */
    @GetMapping("/search-suggest")
    public Result<List<String>> searchSuggest(@RequestParam("keyword") String keyword) {
        return Result.success(productService.searchSuggest(keyword));
    }
}
