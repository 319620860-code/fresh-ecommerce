package com.fresh.controller;

import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PlatformTicketHandleForm;
import com.fresh.dto.PlatformTicketVO;
import com.fresh.service.PlatformTicketService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 平台管理端：用户介入工单的处理入口。
 *
 * <ul>
 *   <li>GET  /api/admin/platform-tickets?status=ACTIVE：待处理 / 全部工单；</li>
 *   <li>POST /api/admin/platform-tickets/{ticketNo}/handle：先行退款 / 责令商家限时处理 / 驳回。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/platform-tickets")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问介入工单")
public class AdminPlatformTicketController {

    @Autowired
    private PlatformTicketService platformTicketService;

    @GetMapping
    public Result<List<PlatformTicketVO>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo) {
        return Result.success(platformTicketService.adminList(status, orderNo));
    }

    @PostMapping("/{ticketNo}/handle")
    public Result<PlatformTicketVO> handle(
            @PathVariable String ticketNo,
            @RequestBody @Valid PlatformTicketHandleForm form) {
        return Result.success(platformTicketService.handle(UserContext.getUserId(), ticketNo, form));
    }
}
