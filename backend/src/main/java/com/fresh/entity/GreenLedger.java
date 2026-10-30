package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 绿色账本：一笔订单中「临期折扣成交」的惜食减碳记录（订单号唯一，幂等） */
@Data
@TableName("green_ledger")
public class GreenLedger {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long orderId;
    private String orderNo;
    private Long merchantId;
    private Integer itemsCount;
    private BigDecimal weightKg;
    private BigDecimal co2Kg;
    private Integer points;
    private LocalDateTime createdAt;
}
