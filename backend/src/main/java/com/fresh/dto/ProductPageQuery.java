package com.fresh.dto;

import lombok.Data;

/**
 * 商品分页查询参数。
 */
@Data
public class ProductPageQuery {

    /** 分类 ID（可选） */
    private Long categoryId;

    /** 关键词（匹配名称/副标题） */
    private String keyword;

    /** 商家 ID（可选）：宣传页导流「只看这家店」按店铺筛选商品 */
    private Long merchantId;

    /** 上架状态（仅管理端分页使用）：1-上架 0-下架，null 表示不限 */
    private Integer status;

    /** 新鲜度分级：FRESH/COLD/FROZEN（可选） */
    private String freshnessLevel;

    /** 仅看冷链商品：true 时 coldChainRequired=1 */
    private Boolean coldChain;

    /** 仅看临期折扣商品：true 时仅返回有生效折扣的商品 */
    private Boolean discount;

    /** 份量标签筛选（D6 一人食场景）：SMALL-一人份小包装 FAMILY-家庭装 */
    private String servingTag;

    /** 排序：sales-销量 price_asc-价格从低到高 price_desc-价格从高到低（默认综合） */
    private String sort;

    /** 页码，默认 1 */
    private Long page = 1L;

    /** 每页数量，默认 12 */
    private Long size = 12L;
}
