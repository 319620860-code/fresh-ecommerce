package com.fresh.dto;

import lombok.Data;

/**
 * 补货建议：生鲜「损耗率 vs 缺货率」均衡算法的输出。
 *
 * <p>算法同时施加两个方向的约束：</p>
 * <ul>
 *   <li><b>防缺货（下界）</b>：补货量须覆盖「采购周期 + 安全天数」，否则会断货；</li>
 *   <li><b>防损耗（上界）</b>：覆盖天数被「剩余保质期」封顶——补进来的货要能在过期前卖掉，
 *       否则补货等于制造损耗。</li>
 * </ul>
 * <p>两个约束冲突时（保质期短 + 销量慢 + 库存积压），结论从「补货」转为「折扣清仓」。</p>
 */
@Data
public class RestockAdviceVO {

    private Long productId;

    private String productName;

    private Integer currentStock;

    private Integer alertThreshold;

    /** 近 14 天日均销量（件/天） */
    private Double avgDaily;

    /** 按日均销量推算的可售天数 */
    private Double daysToStockout;

    /** 剩余保质期天数（无保质期字段时为 null） */
    private Integer shelfLeft;

    /** 建议覆盖天数（= min(采购周期+安全天数, 剩余保质期)） */
    private Integer coverDays;

    /** ABC 分类：A-重点品 / B-次重点 / C-长尾品（论文 4.2） */
    private String abcLevel;

    /** 采购到货周期（天），即 ROP 中的 lead time */
    private Integer leadTimeDays;

    /** 动态安全库存（件）：z × 日需求波动 × √采购周期 */
    private Double safetyStock;

    /** 再订货点 ROP（件）：库存跌破此线即应补货 */
    private Double rop;

    /** 建议补货数量（决策为 DISCOUNT/NONE 时为 0） */
    private Integer suggestQty;

    /** 决策：RESTOCK-建议补货 DISCOUNT-建议折扣清仓 NONE-暂不需要 */
    private String decision;

    private String decisionText;

    /** 决策理由（讲清两个约束如何权衡，供商家理解） */
    private String reason;
}
