package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 智能补货建议行（供应链「以销定采」联动）：在补货算法输出之上附加采购落地信息，
 * 供前端「一键生成采购单」直接使用，打通 预测 → 补货建议 → 采购单 链路。
 */
@Data
public class RestockSuggestionVO {

    private Long productId;

    private String productName;

    private Integer currentStock;

    /** 再订货点 ROP（件）：库存跌破此线即应补货 */
    private Double rop;

    /** 建议补货数量 */
    private Integer suggestQty;

    /** 决策：RESTOCK-建议补货 DISCOUNT-建议折扣清仓 NONE-暂不需要 */
    private String decision;

    private String decisionText;

    /** 决策理由 */
    private String reason;

    /** ABC 分类：A-重点品 / B-次重点 / C-长尾品 */
    private String abcLevel;

    /** 按日均销量推算的可售天数 */
    private Double daysToStockout;

    /** 建议采购单价（取商品成本价 costPrice；无则为 null） */
    private BigDecimal unitPrice;

    /** 推荐供应商 id（取该商品最近一张采购单的供应商；无历史采购则为 null） */
    private Long supplierId;

    /** 推荐供应商名称（无历史采购时为「待选供应商」占位文案） */
    private String supplierName;

    /** 推荐供应商履约评分（0~100；无采购记录为 null） */
    private Double supplierScore;

    /** 评分等级 A/B/C/D；无数据为 N */
    private String supplierGrade;

    /** 超标提示（退货率/过期未售率超观察线时给出，正常为 null） */
    private String supplierWarning;
}
