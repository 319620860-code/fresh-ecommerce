package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.DataQualityEventStatsVO;
import com.fresh.dto.DataQualityEventVO;

/**
 * 数据质量事件中心（P1-D2）：
 * <ul>
 *   <li>{@link #record} 是给规则执行方（门店闸门 / 价格护栏 / 秒杀对账）用的显式写入接口；</li>
 *   <li>{@link #list} / {@link #stats} 供管理端查询与统计；</li>
 *   <li>{@link #handle} 完成事件闭环（已处理 / 忽略）。</li>
 * </ul>
 */
public interface DataQualityEventService {

    /**
     * 记录一条数据质量事件。
     *
     * <p>幂等：同一 {@code ruleCode + bizKey + 当天} 只落一条；重复调用不新增，
     * 仅在原事件仍为 OPEN 时刷新 severity/detail。该方法不吞异常，调用方可自行决定是否旁路。</p>
     *
     * @param domain   STORE/PRODUCT/ORDER/PRICE/STOCK/DELIVERY/COMPETITOR
     * @param ruleCode 规则码
     * @param severity BLOCK/WARN/INFO
     * @param bizKey   业务键，如 merchant:12 / product:345
     * @param detail   可读详情（超长自动截断到 500 字符）
     * @return true-本次新插入；false-当天同键已存在（未重复插入）
     */
    boolean record(String domain, String ruleCode, String severity, String bizKey, String detail);

    /** 管理端分页查询：domain/ruleCode/severity/status 精确过滤，keyword 模糊匹配 bizKey 与 detail；
     * days 为近 N 天（含今天），from/to 为闭区间日期，显式起止优先于 days */
    Page<DataQualityEventVO> list(String domain, String ruleCode, String severity, String status,
                                  String keyword, Integer days, java.time.LocalDate from,
                                  java.time.LocalDate to, int page, int size);

    /** 管理端统计：总量、待处理量、按 domain 分布 */
    DataQualityEventStatsVO stats();

    /**
     * 处理事件：仅 OPEN 可处理，HANDLE → HANDLED，IGNORE → IGNORED。
     *
     * @param adminUserId 当前管理员 user.id
     */
    void handle(Long id, String action, Long adminUserId);
}
