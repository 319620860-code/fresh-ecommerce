package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.CapacityRiskOrderVO;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 运力风险标记（订单 138 缺口）：支付后不撤销已给出的半小时达承诺，但运力实质性
 * 变化时在订单上留痕，供后台筛出「承诺 30 分钟、当前却无可派运力」的订单。
 *
 * <p>风险标记只写 {@code capacity_risk / capacity_risk_reason / capacity_risk_at}，
 * 不修改配送模式、承诺时间与订单状态；运营处置（补派/联系商家/标记处理）另写
 * {@code capacity_risk_handled_*} 留痕列，处置后的订单移出风险清单。</p>
 */
public interface DeliveryCapacityRiskService {

    /** 复核结果：仍处风险的单量 + 本次重置的处置留痕数 */
    record RefreshOutcome(int flagged, int rechecked, LocalDateTime checkedAt) {
    }

    /**
     * 复核某商家全部活跃半小时达订单（PAID/SHIPPED），打标或清标。
     *
     * @return 复核后仍处于风险态的订单数
     */
    int refreshMerchant(Long merchantId);

    /**
     * 全量复核：扫描所有存在活跃半小时达订单的商家。
     *
     * @return 复核后仍处于风险态的订单数
     */
    int refreshAll();

    /**
     * 管理端手动复核：先清除范围内的处置留痕（让已处置单按最新运力事实重新判定），
     * 再逐单打标/清标。merchantId 为空表示全量。
     */
    RefreshOutcome refresh(Long merchantId);

    /** 后台清单：按「承诺半小时达但已无可派运力」分页，已处置单不返回 */
    Page<CapacityRiskOrderVO> pageRisks(Long merchantId, long page, long size);

    /** 补派候选骑手：{merchantId, records[], selectable} */
    Map<String, Object> riders(Long merchantId);

    /** 运营补派骑手：校验订单/门店/骑手后写骑手绑定与处置留痕，承诺时间不变 */
    Map<String, Object> assignRider(String orderNo, Long riderId, boolean force);

    /** 联系商家：给商家账号发站内信并记录联系时间 */
    Map<String, Object> contactMerchant(String orderNo, String note);

    /** 标记已处理：仅留痕并移出清单，不改运力事实 */
    Map<String, Object> handleRisk(String orderNo, String remark);
}
