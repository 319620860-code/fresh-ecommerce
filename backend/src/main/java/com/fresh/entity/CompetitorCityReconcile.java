package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 竞品城市×业态「上报数 vs 实采数」对账行。
 *
 * <p>store_format=ALL 表示城市合计行；其余为业态拆分。差额非 0 时批次判 DEGRADED。</p>
 */
@Data
@TableName("comp_city_reconcile")
public class CompetitorCityReconcile {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long batchId;

    private String competitor;

    private String city;

    /** SUPERMARKET/LIFE/ALL */
    private String storeFormat;

    /** 该城市×业态竞品自报数；无自报口径时为 NULL */
    private Integer reportedTotal;

    /** 该城市×业态实采数 */
    private Integer actualCount;
}
