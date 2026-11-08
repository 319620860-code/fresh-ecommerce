package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.RiskRejectException;
import com.fresh.common.UserContext;
import com.fresh.dto.OrderVO;
import com.fresh.dto.SeckillActivityVO;
import com.fresh.dto.SolarTermSeckillVO;
import com.fresh.service.RiskEventService;
import com.fresh.service.SeckillService;
import com.fresh.service.impl.SeckillServiceImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 秒杀接口：活动列表/详情公开浏览，抢购需登录。
 */
@RestController
@RequestMapping("/api/seckills")
public class SeckillController {

    private static final Logger log = LoggerFactory.getLogger(SeckillController.class);

    private static final String SCENE_SECKILL = "SECKILL";

    @Autowired
    private SeckillService seckillService;

    @Autowired
    private RiskEventService riskEventService;

    /** 秒杀活动列表 */
    @GetMapping
    public Result<List<SeckillActivityVO>> list() {
        return Result.success(seckillService.listActivities());
    }

    /** 节气秒杀专场：当前节气上下文 + 来源为 solar-term 的场次（公开浏览，无需登录） */
    @GetMapping("/solar-term")
    public Result<SolarTermSeckillVO> solarTerm() {
        return Result.success(seckillService.solarTermPage());
    }

    /** 活动详情 */
    @GetMapping("/{id}")
    public Result<SeckillActivityVO> detail(@PathVariable Long id) {
        return Result.success(seckillService.detail(id));
    }

    /** 抢购：返回创建的待支付订单（addressId 可空，空则用默认地址；deviceId 用于 D3 同设备风控计数） */
    @PostMapping("/{id}/kill")
    public Result<OrderVO> kill(@PathVariable Long id,
                                @RequestParam(required = false) Long addressId,
                                @RequestParam(required = false) String deviceId) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        try {
            return Result.success(seckillService.kill(userId, id, addressId, deviceId));
        } catch (SeckillServiceImpl.SoldOutException e) {
            // 此时抢购事务已回滚、连接已归还，审计用 REQUIRED 单连接写入，不会形成双连接。
            recordSoldOut(userId, e, deviceId);
            throw e;
        } catch (RiskRejectException e) {
            // 日限拒绝同理：事务回滚后单连接补写 REJECT，避免事务内 REQUIRES_NEW 抽干连接池
            recordRiskReject(e);
            throw e;
        }
    }

    /** 售罄审计：落库失败只告警，拒绝结果不受影响 */
    private void recordSoldOut(Long userId, SeckillServiceImpl.SoldOutException e, String deviceId) {
        try {
            String device = deviceId == null ? null : deviceId.trim();
            String evidence = "activityId=" + e.getActivityId()
                    + ",productId=" + e.getProductId()
                    + ",remainingStock=" + e.getRemainingStock()
                    + (device == null || device.isEmpty() ? "" : ",device=" + device);
            riskEventService.recordRejectRequired(SCENE_SECKILL, "USER", String.valueOf(userId),
                    "SECKILL_SOLD_OUT", evidence);
        } catch (Exception ex) {
            log.warn("售罄风控事件落库失败 activityId={} userId={}", e.getActivityId(), userId, ex);
        }
    }

    /** 风控日限拒绝审计：落库失败只告警，拒绝结果不受影响 */
    private void recordRiskReject(RiskRejectException e) {
        try {
            riskEventService.recordRejectRequired(e.getScene(), e.getSubjectType(), e.getSubjectId(),
                    e.getRuleCode(), e.getEvidence());
        } catch (Exception ex) {
            log.warn("风控拒绝事件落库失败 scene={} rule={} subject={}",
                    e.getScene(), e.getRuleCode(), e.getSubjectId(), ex);
        }
    }
}
