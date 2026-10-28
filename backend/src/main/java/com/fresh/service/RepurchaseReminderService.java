package com.fresh.service;

import java.util.List;
import java.util.Map;

/**
 * 主动复购/补货提醒（P0-2）：把「复购率报表」升级为「系统主动驱动复购」。
 *
 * <p>两条口径并存：</p>
 * <ul>
 *   <li>定时扫描（{@link #scan()}）：按品类聚合，面向运营侧主动触达；</li>
 *   <li>用户侧清单（{@link #listForUser(Long)}）：按 SKU 统计购买间隔，
 *       供首页「该补货了」卡片展示，与 web-preview 镜像口径一致。</li>
 * </ul>
 *
 * <p>扫描口径：对近 90 天有支付订单的用户，找其购买频次最高的品类；
 * 若该品类距最后一次支付已超过补货间隔（默认 7 天，生鲜周补节奏），
 * 发送「该补货了」站内信（bizNo {@code REPLENISH:userId:categoryId:yyyyMMdd}，天然每日幂等）；
 * 付费会员附「近 90 天累计已省」召回信息。</p>
 */
public interface RepurchaseReminderService {

    /** 到期前多少天开始提醒（与前端文案「到期前 2 天出现」一致） */
    int ADVANCE_DAYS = 2;

    /**
     * 扫描一轮并推送补货提醒，返回本次扫描触达的用户数。
     * 幂等：同用户同品类同天只推一次（bizNo 幂等）。
     */
    int scan();

    /** 用户侧补货清单（按 SKU 购买节奏推算，只读） */
    List<Map<String, Object>> listForUser(Long userId);

    /** 为用户推送补货提醒站内信，返回本次新建条数（bizNo 幂等） */
    int notifyForUser(Long userId);
}
