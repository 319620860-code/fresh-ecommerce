package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 批次级视图 VO（生鲜 FIFO / 临期精度）：
 * 一条已入库采购单即一个批次，带生产/到期时间与剩余可售量。
 */
@Data
public class PurchaseBatchVO {

    private Long id;
    private String purchaseNo;
    private String batchNo;
    private Long productId;
    private String productName;
    private Integer quantity;
    /** 剩余可售量：优先取批次当前可用量（已扣订单售出与到期报废），无批次记录时回退为 采购量-已退货量 */
    private Integer remaining;
    private String supplier;
    private LocalDateTime producedAt;
    private LocalDateTime expiresAt;
    /** 距到期天数（负数表示已过期） */
    private Long daysLeft;
}
