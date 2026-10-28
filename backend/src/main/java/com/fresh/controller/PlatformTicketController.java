package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PlatformTicketCreateForm;
import com.fresh.dto.PlatformTicketVO;
import com.fresh.service.PlatformTicketService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 平台介入工单（用户侧，需登录）。
 *
 * <ul>
 *   <li>POST /api/platform-tickets：对已支付订单发起介入（严重超时 / 退款被拒 / 售后被拒 / 其他）；</li>
 *   <li>GET /api/platform-tickets?orderNo=：我的介入工单及处理进度。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/platform-tickets")
public class PlatformTicketController {

    @Autowired
    private PlatformTicketService platformTicketService;

    @PostMapping
    public Result<PlatformTicketVO> create(@RequestBody @Valid PlatformTicketCreateForm form) {
        return Result.success(platformTicketService.create(currentUserId(), form));
    }

    @GetMapping
    public Result<List<PlatformTicketVO>> myTickets(@RequestParam(required = false) String orderNo) {
        return Result.success(platformTicketService.myTickets(currentUserId(), orderNo));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }
}
