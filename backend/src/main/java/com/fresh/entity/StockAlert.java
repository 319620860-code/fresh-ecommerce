package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 库存预警（库存低于阈值时由定时任务自动生成）。
 */
@Data
@TableName("stock_alert")
public class StockAlert {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商品 product.id */
    private Long productId;

    /** 预警类型：LOW_STOCK-低库存 EXPIRING-临期 */
    private String alertType;

    /** 预警阈值 */
    private Integer alertThreshold;

    /** 触发时的库存 */
    private Integer currentStock;

    /** 备注（如临期天数） */
    private String remark;

    /** 状态：PENDING-待处理 HANDLED-已处理 IGNORED-已忽略 */
    private String status;

    /** 处理人（user.id） */
    private Long handledBy;

    /** 处理时间 */
    private LocalDateTime handledAt;

    private LocalDateTime createdAt;
}
