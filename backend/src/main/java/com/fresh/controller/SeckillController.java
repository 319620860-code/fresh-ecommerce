package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.OrderVO;
import com.fresh.dto.SeckillActivityVO;
import com.fresh.dto.SolarTermSeckillVO;
import com.fresh.service.SeckillService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 秒杀接口：活动列表/详情公开浏览，抢购需登录。
 */
@RestController
@RequestMapping("/api/seckills")
public class SeckillController {

    @Autowired
    private SeckillService seckillService;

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

    /** 抢购：返回创建的待支付订单（addressId 可空，空则用默认地址） */
    @PostMapping("/{id}/kill")
    public Result<OrderVO> kill(@PathVariable Long id,
                                @RequestParam(required = false) Long addressId) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(seckillService.kill(userId, id, addressId));
    }
}
