package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 我的订单「按组聚合分页」的组行（内部查询结果，不对外暴露）。
 *
 * <p>订单列表以 {@code group_no} 为分页单位：组内取最早创建时间参与排序，
 * 每页先选出整组，再回查组内全部子单，保证同一笔合单不会被拆到两页。</p>
 */
@Data
public class GroupPageRow {

    /** 组号（单店铺订单为自身订单号） */
    private String groupNo;

    /** 组内最早创建时间（组排序键，与旧列表的 created_at 倒序一致） */
    private LocalDateTime minCreatedAt;

    /** 组内最大订单主键（同秒创建时的稳定次序兜底） */
    private Long maxId;
}
