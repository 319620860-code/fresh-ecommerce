package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.OrderVO;
import com.fresh.dto.PresaleActivityVO;
import com.fresh.service.PresaleService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 预售接口：活动列表/详情公开浏览，预约需登录。
 */
@RestController
@RequestMapping("/api/presales")
public class PresaleController {

    @Autowired
    private PresaleService presaleService;

    /** 预售活动列表 */
    @GetMapping
    public Result<List<PresaleActivityVO>> list() {
        return Result.success(presaleService.listActivities());
    }

    /** 活动详情 */
    @GetMapping("/{id}")
    public Result<PresaleActivityVO> detail(@PathVariable Long id) {
        return Result.success(presaleService.detail(id));
    }

    /** 预约/抢购：返回创建的待支付订单（addressId 可空，空则用默认地址） */
    @PostMapping("/{id}/reserve")
    public Result<OrderVO> reserve(@PathVariable Long id,
                                   @RequestParam(required = false) Long addressId) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(presaleService.reserve(userId, id, addressId));
    }
}
