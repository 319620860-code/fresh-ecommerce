package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.entity.BlindBox;
import com.fresh.entity.GreenLedger;
import com.fresh.entity.Order;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.PresaleOrder;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SeckillOrder;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.GreenLedgerMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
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
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private BlindBoxMapper blindBoxMapper;
    @Autowired
    private GreenLedgerMapper greenLedgerMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;

    /** 订单号（绿账本按 orderNo 关联）；取不到返回空串，查询自然落空 */
    private String orderNoOf(Long orderId) {
        com.fresh.entity.Order o = orderMapper.selectById(orderId);
        return o == null || o.getOrderNo() == null ? "" : o.getOrderNo();
    }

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
        // 绿账本：整单退款/取消回收绿积分与减碳记录（幂等按 GREEN_REVOKE 流水）
        GreenLedger green = greenLedgerMapper.selectOne(new LambdaQueryWrapper<GreenLedger>()
                .eq(GreenLedger::getOrderNo, orderNoOf(orderId)).last("limit 1"));
        if (green != null) {
            Long revoked = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                    .eq(PointsLedger::getBizNo, "GREEN_REVOKE:" + green.getOrderNo()));
            if ((revoked == null || revoked == 0) && green.getPoints() != null && green.getPoints() > 0) {
                userMapper.update(null, new LambdaUpdateWrapper<User>()
                        .eq(User::getId, green.getUserId())
                        .setSql("points = GREATEST(COALESCE(points,0) - " + green.getPoints() + ", 0)"));
                User after = userMapper.selectById(green.getUserId());
                PointsLedger p = new PointsLedger();
                p.setUserId(green.getUserId());
                p.setChangeType("REVOKE");
                p.setPoints(green.getPoints());
                p.setBalance(after == null || after.getPoints() == null ? 0 : (int) (long) after.getPoints());
                p.setBizNo("GREEN_REVOKE:" + green.getOrderNo());
                p.setRemark("全额退款回收绿积分（减碳记录作废）");
                p.setExpired(0);
                pointsLedgerMapper.insert(p);
            }
            greenLedgerMapper.deleteById(green.getId());
        }

        // 惜食盲盒：取消/退单回补盲盒库存（备注含 [BLIND_BOX:{id}] 标记）
        Order order = orderMapper.selectById(orderId);
        if (order != null && order.getRemark() != null) {
            String remark = order.getRemark();
            int start = remark.indexOf("[BLIND_BOX:");
            int end = start < 0 ? -1 : remark.indexOf(']', start);
            if (end > start) {
                Long boxId = Long.parseLong(remark.substring(start + "[BLIND_BOX:".length(), end));
                blindBoxMapper.update(null, new LambdaUpdateWrapper<BlindBox>()
                        .eq(BlindBox::getId, boxId)
                        .setSql("stock = stock + 1"));
            }
        }
    }
}
