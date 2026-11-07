package com.fresh.service;

import com.fresh.dto.SeckillReconcileRowVO;
import com.fresh.dto.SeckillReconcileRunVO;

import java.util.List;

/**
 * 秒杀库存对账（P2）：
 *
 * <p>秒杀是双轨库存——{@code seckill_activity.seckill_stock}（活动名额）与
 * {@code product.stock}（商品现货）各自扣减、互不划拨。本服务每天把两本账摊平：</p>
 * <ul>
 *   <li>额度账：投放初始库存 - 成交条数 应等于当前剩余；</li>
 *   <li>流水账：成交条数 应等于 {@code stock_log} 中这批订单的净出库量。</li>
 * </ul>
 * 差异按阈值分级（OK/WARN/BLOCK），非零差异写入 {@code data_quality_event}
 * （rule_code=SECKILL_STOCK_DIFF），平台端数据质量事件中心即可看见；
 * 同日同活动只落一条，因此事件列表本身就是可回溯的对账历史。
 */
public interface SeckillReconcileService {

    /**
     * 实时计算当前对账日报，不写事件。
     *
     * <p>首次遇到没有初始库存基线的活动时，会按「当前剩余 + 已成交」推定并回填
     * {@code seckill_activity.initial_stock}——基线只建一次，之后的库存改动都会体现为差异。</p>
     */
    List<SeckillReconcileRowVO> preview();

    /**
     * 执行一次对账：计算结果并把每一行写入 {@code data_quality_event}。
     * 差异为 0 的行写 INFO（作为当天「对账通过」的历史记录），非零按阈值写 WARN/BLOCK。
     */
    SeckillReconcileRunVO run();

    /**
     * 查询历史对账记录：从 {@code data_quality_event} 中读取 SECKILL_STOCK_DIFF 日对账事件。
     *
     * @param days       回溯天数（1~90，默认 7）
     * @param activityId 只看某一活动（可空）
     */
    List<SeckillReconcileRowVO> history(int days, Long activityId);
}
