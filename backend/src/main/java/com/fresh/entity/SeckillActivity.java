package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 秒杀活动。
 */
@Data
@TableName("seckill_activity")
public class SeckillActivity {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 活动标题 */
    private String title;

    /** 秒杀商品 product.id */
    private Long productId;

    /** 秒杀价 */
    private BigDecimal seckillPrice;

    /** 秒杀库存（剩余） */
    private Integer seckillStock;

    /**
     * 投放初始库存（P2 对账基线）：只在首次对账时回填，之后不随扣减变化。
     * 为空表示尚未建立基线，对账任务按「当前剩余 + 已成交」推定并回填。
     */
    private Integer initialStock;

    /** 每人限购数量 */
    private Integer limitPerUser;

    /** 开始时间 */
    private LocalDateTime startTime;

    /** 结束时间 */
    private LocalDateTime endTime;

    /** 状态：1-启用 0-停用 */
    private Integer status;

    /** 活动来源：solar-term-节气推荐采纳；NULL-商家自建或演示种子 */
    private String source;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
