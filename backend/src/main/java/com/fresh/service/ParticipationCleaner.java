package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.PresaleOrder;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SeckillOrder;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.PresaleOrderMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SeckillOrderMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 秒杀/预售参与名额释放器：
 * 订单被取消（用户取消 / 超时自动取消）时调用——删除参与记录并回补活动库存，
 * 使用户可以重新参与同一场秒杀/预售（参与记录的唯一键 uk_activity_user 不跨取消保留）。
 */
@Component
public class ParticipationCleaner {

    @Autowired
    private SeckillOrderMapper seckillOrderMapper;
    @Autowired
    private PresaleOrderMapper presaleOrderMapper;
    @Autowired
    private SeckillActivityMapper seckillActivityMapper;
    @Autowired
    private PresaleActivityMapper presaleActivityMapper;

    /** 按订单 ID 释放其占用的秒杀/预售名额（幂等：无参与记录时静默跳过） */
    @Transactional
    public void releaseByOrderId(Long orderId) {
        if (orderId == null) {
            return;
        }
        SeckillOrder so = seckillOrderMapper.selectOne(new LambdaQueryWrapper<SeckillOrder>()
                .eq(SeckillOrder::getOrderId, orderId).last("limit 1"));
        if (so != null) {
            seckillOrderMapper.deleteById(so.getId());
            seckillActivityMapper.update(null, new LambdaUpdateWrapper<SeckillActivity>()
                    .eq(SeckillActivity::getId, so.getActivityId())
                    .setSql("seckill_stock = seckill_stock + 1"));
        }
        PresaleOrder po = presaleOrderMapper.selectOne(new LambdaQueryWrapper<PresaleOrder>()
                .eq(PresaleOrder::getOrderId, orderId).last("limit 1"));
        if (po != null) {
            presaleOrderMapper.deleteById(po.getId());
            presaleActivityMapper.update(null, new LambdaUpdateWrapper<PresaleActivity>()
                    .eq(PresaleActivity::getId, po.getActivityId())
                    .setSql("presale_stock = presale_stock + 1"));
        }
    }
}
