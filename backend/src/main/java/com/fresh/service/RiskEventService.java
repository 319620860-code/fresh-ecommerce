package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.RiskEventStatsVO;
import com.fresh.entity.RiskEvent;

/**
 * 风控事件服务：拦截/放行留痕、当日计数与查询统计。
 */
public interface RiskEventService {

    /**
     * 记录一条 REJECT 事件。
     *
     * <p>使用独立事务写入：调用方通常会紧接着抛出业务异常回滚主事务，
     * 拦截证据必须能在回滚后仍然留库。</p>
     */
    void recordReject(String scene, String subjectType, String subjectId, String ruleCode, String evidence);

    /**
     * 记录一条 REJECT 事件，加入调用方事务（调用方无事务时自建一个）。
     *
     * <p>用于售罄这类高频拒绝路径：调用点必须位于业务事务之外，
     * 避免每个失败请求同时占用两条数据库连接、抽干连接池。</p>
     */
    void recordRejectRequired(String scene, String subjectType, String subjectId, String ruleCode, String evidence);

    /**
     * 记录一条 PASS 事件（用于放行审计与设备维度当日计数）。
     */
    void recordPass(String scene, String subjectType, String subjectId, String ruleCode, String evidence);

    /** 某场景下某主体当日的风控事件数（含 PASS/REJECT/REVIEW） */
    long countToday(String scene, String subjectType, String subjectId);

    /** 分页查询：按场景/主体/规则/决策过滤，days 为最近天数（<=0 不过滤时间） */
    Page<RiskEvent> page(String scene, String subjectType, String subjectId,
                         String ruleCode, String decision, Integer days, long page, long size);

    /** 统计：最近 days 天（可选按场景过滤）的总量、决策分布与分组计数 */
    RiskEventStatsVO stats(int days, String scene);

    /**
     * 人工复核一条 REVIEW 事件：写入 reviewed / reviewed_by / reviewed_at / review_conclusion。
     *
     * @param conclusion 复核结论，空则写入“已人工复核”，超长截断到 200 字
     * @return 更新后的事件
     */
    RiskEvent review(Long id, String conclusion, Long reviewerId);
}
