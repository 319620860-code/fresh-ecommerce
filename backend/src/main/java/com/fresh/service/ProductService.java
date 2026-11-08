package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.CartCrossSellVO;
import com.fresh.dto.ProductDetailVO;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;
import com.fresh.dto.TemperaturePointVO;

import java.util.List;

/**
 * 商品服务：列表筛选/排序、详情、热销榜、智能推荐。
 */
public interface ProductService {

    /** 分页查询（分类/关键词/新鲜度/冷链/临期折扣筛选 + 排序） */
    Page<ProductVO> page(ProductPageQuery query);

    /** 管理端商品分页：含下架商品，支持商家/分类/状态筛选，默认按 id 倒序 */
    Page<ProductVO> adminPage(ProductPageQuery query);

    /**
     * 平台/商家共用的上下架状态变更（唯一状态变更实现）。
     * 返回该商品当前在途订单数（PAID/SHIPPED），供平台下架时提示，不影响在途订单履约。
     */
    int updateStatus(Long productId, Integer status);

    /**
     * 搜索同义词建议：同组别名中仅保留能命中在售商品的词，避免“点了建议仍是空结果”。
     */
    List<String> searchSuggest(String keyword);

    /** 商品详情（含商家、分类、生效折扣、相关推荐、可见性与规格有效性） */
    ProductDetailVO detail(Long id);

    /**
     * 商品详情 + 指定规格校验：specId 不存在/已下架时抛 409，明确拒绝而不是回落商品基础价。
     */
    ProductDetailVO detail(Long id, Long specId);

    /** 扫码购：解析商品条码（69+8 位商品号+Luhn 校验位）→ 商品概要 */
    java.util.Map<String, Object> scan(String code);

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
     * 购物车搭配购（P1-5）：按全站已支付订单的商品共现，推荐「常与购物车商品一起买」的 Top-N；
     * 共现不足时用购物车商品所属分类的热销补位，空车退化为全站热销。
     */
    CartCrossSellVO cartCrossSell(Long userId, int limit);

    /**
     * 冷链温控曲线（D3 品质可视化）：返回该商品最近 limit 条温控采样（按时间正序，含温区合规区间）。
     * 仅上架商品可查；非冷链或无采样返回空列表。
     */
    List<TemperaturePointVO> coldChainRecords(Long productId, int limit);

    /** 登记到货提醒（站内信 bizNo 幂等，恢复供应后通知用户） */
    void arrivalReminder(Long userId, Long productId);
}
