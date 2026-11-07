package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 秒杀库存对账任务的一次执行结果（P2）。
 */
@Data
public class SeckillReconcileRunVO {

    /** 纳入对账的活动数 */
    private int scanned;

    /** 本次新插入的事件数（同日同活动重复执行不新增，只刷新详情） */
    private int created;

    /** 对账通过（差异为 0）的活动数 */
    private int ok;

    /** WARN 级差异活动数 */
    private int warn;

    /** BLOCK 级差异活动数 */
    private int block;

    private LocalDateTime ranAt;

    private List<SeckillReconcileRowVO> rows;
}
