package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.entity.BlindBox;
import com.fresh.entity.BlindBoxItem;
import com.fresh.entity.GreenLedger;
import com.fresh.entity.Order;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.Product;
import com.fresh.entity.StockLog;
import com.fresh.entity.User;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.PresaleOrder;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SeckillOrder;
import com.fresh.mapper.BlindBoxItemMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.GreenLedgerMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.StockLogMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.PresaleOrderMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SeckillOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 秒杀/预售参与名额释放器：
 * 订单被取消（用户取消 / 超时自动取消）时调用——删除参与记录并回补活动库存，
 * 使用户可以重新参与同一场秒杀/预售（参与记录的唯一键 uk_activity_user 不跨取消保留）。
 *
 * <p>本类同时处理绿积分回收与惜食盲盒库存回补，二者都做了幂等保护：
 * 绿积分依赖 {@code points_ledger.biz_no} 唯一键（插入失败即跳过），
 * 盲盒回补依赖 {@code stock_log} 的 {@code BLIND_BOX_REFUND} 标记流水查重。</p>
 */
@Component
public class ParticipationCleaner {

    private static final Logger log = LoggerFactory.getLogger(ParticipationCleaner.class);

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
    private BlindBoxItemMapper blindBoxItemMapper;
    @Autowired
    private GreenLedgerMapper greenLedgerMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;
    @Autowired
    private StockLogMapper stockLogMapper;
    @Autowired
    private ProductMapper productMapper;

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

        Order order = orderMapper.selectById(orderId);
        String orderNo = order == null || order.getOrderNo() == null ? "" : order.getOrderNo();
        revokeGreenPoints(orderNo);
        restoreBlindBoxStock(order);
    }

    /**
     * 绿账本：整单退款/取消回收绿积分与减碳记录。
     * 幂等闸门是 {@code points_ledger.biz_no} 唯一键——先插流水，插入成功才扣积分；
     * 重复执行时插入抛 DuplicateKeyException，直接跳过，不存在「查→插」竞态。
     */
    private void revokeGreenPoints(String orderNo) {
        GreenLedger green = greenLedgerMapper.selectOne(new LambdaQueryWrapper<GreenLedger>()
                .eq(GreenLedger::getOrderNo, orderNo).last("limit 1"));
        if (green == null) {
            return;
        }
        int pts = green.getPoints() == null ? 0 : green.getPoints();
        if (pts > 0) {
            User user = userMapper.selectById(green.getUserId());
            int before = user == null || user.getPoints() == null ? 0 : (int) (long) user.getPoints();
            PointsLedger ledger = new PointsLedger();
            ledger.setUserId(green.getUserId());
            ledger.setChangeType("REVOKE");
            ledger.setPoints(pts);
            ledger.setBalance(Math.max(before - pts, 0));
            ledger.setBizNo("GREEN_REVOKE:" + green.getOrderNo());
            ledger.setRemark("全额退款回收绿积分（减碳记录作废）");
            ledger.setExpired(0);
            try {
                pointsLedgerMapper.insert(ledger);
                userMapper.update(null, new LambdaUpdateWrapper<User>()
                        .eq(User::getId, green.getUserId())
                        .setSql("points = GREATEST(COALESCE(points,0) - " + pts + ", 0)"));
            } catch (DuplicateKeyException e) {
                log.info("绿积分已回收，跳过重复记账: orderNo={}", green.getOrderNo());
            }
        }
        greenLedgerMapper.deleteById(green.getId());
    }

    /**
     * 惜食盲盒：取消/退单回补盲盒库存（备注含 [BLIND_BOX:{id}] 标记）。
     * 用 {@code stock_log} 的 BLIND_BOX_REFUND 标记流水做幂等查重，重复执行不再 +1。
     */
    private void restoreBlindBoxStock(Order order) {
        if (order == null || order.getRemark() == null) {
            return;
        }
        String remark = order.getRemark();
        int start = remark.indexOf("[BLIND_BOX:");
        int end = start < 0 ? -1 : remark.indexOf(']', start);
        if (end <= start) {
            return;
        }
        long boxId;
        try {
            boxId = Long.parseLong(remark.substring(start + "[BLIND_BOX:".length(), end));
        } catch (NumberFormatException e) {
            log.warn("盲盒订单备注解析失败，跳过回补: orderNo={}", order.getOrderNo());
            return;
        }

        Long done = stockLogMapper.selectCount(new LambdaQueryWrapper<StockLog>()
                .eq(StockLog::getBizType, "BLIND_BOX_REFUND")
                .eq(StockLog::getBizNo, order.getOrderNo()));
        if (done != null && done > 0) {
            return;
        }

        BlindBox box = blindBoxMapper.selectById(boxId);
        if (box == null) {
            return;
        }
        int updated = blindBoxMapper.update(null, new LambdaUpdateWrapper<BlindBox>()
                .eq(BlindBox::getId, boxId)
                .setSql("stock = stock + 1"));
        if (updated == 0) {
            return;
        }

        // 标记流水：change_qty=0，仅作为幂等凭据（真实变动发生在 blind_box.stock）
        BlindBoxItem first = blindBoxItemMapper.selectOne(new LambdaQueryWrapper<BlindBoxItem>()
                .eq(BlindBoxItem::getBoxId, boxId)
                .orderByAsc(BlindBoxItem::getId)
                .last("limit 1"));
        if (first == null) {
            log.warn("盲盒无内含商品，无法写幂等标记: orderNo={} boxId={}", order.getOrderNo(), boxId);
            return;
        }
        Product product = productMapper.selectById(first.getProductId());
        int stock = product == null || product.getStock() == null ? 0 : product.getStock();
        StockLog marker = new StockLog();
        marker.setMerchantId(box.getMerchantId());
        marker.setProductId(first.getProductId());
        marker.setChangeQty(0);
        marker.setBeforeStock(stock);
        marker.setAfterStock(stock);
        marker.setBizType("BLIND_BOX_REFUND");
        marker.setBizNo(order.getOrderNo());
        marker.setRemark("惜食盲盒取消回补（不涉及商品库存）");
        stockLogMapper.insert(marker);
    }
}
