package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单行批次分配台账：记录某订单行从哪些批次扣了多少，
 * 取消/退款时据此精确回补到原批次，避免"回补到新批次"污染 FEFO 与临期口径。
 */
@Data
@TableName("order_item_batch")
public class OrderItemBatch {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;

    private Long orderItemId;

    private Long productId;

    private Long batchId;

    private Integer quantity;

    private LocalDateTime createdAt;
}
