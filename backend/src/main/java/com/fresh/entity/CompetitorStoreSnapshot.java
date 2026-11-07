package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 竞品门店快照（按批次只读）。
 */
@Data
@TableName("comp_store_snapshot")
public class CompetitorStoreSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long batchId;

    private String competitor;

    private String city;

    /** SUPERMARKET-超市 LIFE-生活 */
    private String storeFormat;

    private String storeName;

    private String address;

    private BigDecimal latitude;

    private BigDecimal longitude;

    /** 线上营业开始 */
    private LocalTime onlineStart;

    /** 线上营业结束 */
    private LocalTime onlineEnd;
}
