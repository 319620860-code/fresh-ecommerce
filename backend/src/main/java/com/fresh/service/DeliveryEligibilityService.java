package com.fresh.service;

import com.fresh.dto.DeliveryEligibilityVO;
import com.fresh.entity.Address;

/**
 * 配送资格统一判定（P0-2）：输入门店与收货地址，输出配送模式 + 不可达原因码 + 直线距离。
 *
 * <p>判定顺序固定：坐标完整性 → 门店半径 → 城市是否有配送区域 → 区县冷链覆盖
 * → 营业时段 → 运力可派。城市只决定「能否配送」，门店半径决定「是否半小时达」；
 * 不可达降级 STANDARD 并返回原因码，只有城市完全不支持配送才拒单。</p>
 */
public interface DeliveryEligibilityService {

    /**
     * 完整判定（含运力可派），下单主链路使用。
     *
     * @param requireColdChain 订单是否含需冷链商品（仅此时参与区县冷链覆盖判定）
     */
    DeliveryEligibilityVO evaluate(Long merchantId, Address address, boolean requireColdChain);

    /**
     * 可指定是否检查运力：支付后再复判时传 false，运力交给实际派单与补派任务，
     * 避免骑手短暂离线就把已成立的半小时达承诺降级。
     */
    DeliveryEligibilityVO evaluate(Long merchantId, Address address, boolean requireColdChain,
                                   boolean checkRiderCapacity);

    /**
     * 只读判断「当前是否还有可派骑手」：供支付后运力风险标记使用。
     *
     * <p>刻意不经过营业时段/半径/冷链等前置步骤——风险语义只看「此刻有没有运力」，
     * 否则晚间会先返回 OFF_HOURS，掩盖真实的 NO_RIDER。平台运力渠道与门店缺坐标
     * 无法判定时返回 true（宁可不打标，避免误报）；收货地址被删除/缺坐标时退化为
     * 只看「在线 + 并单余量」。</p>
     */
    boolean hasDispatchableRider(Long merchantId, Address address);
}
