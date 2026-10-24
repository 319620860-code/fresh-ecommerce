package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.ProductDetailVO;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;

import java.util.List;

/**
 * 商品服务：列表筛选/排序、详情、热销榜、智能推荐。
 */
public interface ProductService {

    /** 分页查询（分类/关键词/新鲜度/冷链/临期折扣筛选 + 排序） */
    Page<ProductVO> page(ProductPageQuery query);

    /** 商品详情（含商家、分类、生效折扣、相关推荐） */
    ProductDetailVO detail(Long id);

    /** 热销榜 */
    List<ProductVO> hotList(int limit);

    /**
     * 智能推荐（内容 + 行为的加权打分）。
     *
     * @param userId           当前登录用户（可为 null，匿名时退化为热度推荐）
     * @param seedProductId    种子商品：详情页「相似推荐」传当前商品，首页「猜你喜欢」传 null
     * @param preferCategoryId 额外偏好分类（可选）
     * @param limit            返回条数
     */
    List<ProductVO> recommend(Long userId, Long seedProductId, Long preferCategoryId, int limit);

    /**
     * 冷链温控曲线（D3 品质可视化）：返回该商品最近 limit 条温控采样（按时间正序）。
     * 仅上架商品可查；非冷链或无采样返回空列表。
     */
    List<com.fresh.entity.TemperatureRecord> coldChainRecords(Long productId, int limit);
}
