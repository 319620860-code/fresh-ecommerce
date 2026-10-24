package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 库存健康度：把「损耗率」与「缺货风险」两个方向的失衡放在一起量化。
 *
 * <p>生鲜经营的核心矛盾：备货多了 → 损耗（临期报废）；备货少了 → 缺货（错失销售）。
 * 本 VO 让商家同时看到自己偏向哪一侧，并据此调整补货策略。</p>
 */
@Data
public class StockHealthVO {

    /** 损耗总量（件）：DAMAGE + EXPIRE */
    private Long lossQty;

    /** 入库总量（件）：库存守恒口径 = 当前库存 + 累计出库量 */
    private Long inQty;

    /** 损耗率（%）= 损耗 / 入库总量（对齐行业口径，叮咚 1.5%、行业平均 8%） */
    private BigDecimal lossRate;

    /** 在售商品数 */
    private Integer onSaleCount;

    /** 缺货风险商品数：预计可售天数 < 3 天 */
    private Integer stockoutRiskCount;

    /** 缺货风险占比（%） */
    private BigDecimal stockoutRiskRate;

    /** 临期风险商品数：PENDING 临期预警 */
    private Integer expiringCount;

    /** 损耗 TOP 商品 */
    private List<ProductLossVO> topLoss;

    /** 健康度结论（人话：偏向损耗侧 / 偏向缺货侧 / 相对均衡） */
    private String conclusion;
}
