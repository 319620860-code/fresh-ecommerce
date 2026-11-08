package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.OrderVO;
import com.fresh.service.AfterSaleService;
import com.fresh.service.OrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * 平台管理端：订单管理。
 *
 * <ul>
 *   <li>GET  /api/admin/orders：全平台订单分页（默认创建时间倒序，列表默认脱敏）；</li>
 *   <li>GET  /api/admin/orders/{orderNo}：订单详情（默认脱敏，附售后记录）；</li>
 *   <li>POST /api/admin/orders/{orderNo}/reveal-receiver：查看收货人明文，写 ops_audit_log。</li>
 * </ul>
 *
 * <p>与消费者订单接口（/api/orders，按当前用户隔离）互不影响。</p>
 */
@RestController
@RequestMapping("/api/admin/orders")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看全平台订单")
public class AdminOrderController {

    private static final DateTimeFormatter DATE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private OrderService orderService;

    @Autowired
    private AfterSaleService afterSaleService;

    /** 全平台订单分页：全局脱敏；筛选参数与导出共用同一套 */
    @GetMapping
    public Result<Page<OrderVO>> page(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) String startTime,
            @RequestParam(required = false) String endTime,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(orderService.adminPage(status, orderNo, merchantId,
                parseTime(startTime, false), parseTime(endTime, true), page, size));
    }

    /** 订单详情：默认脱敏；售后记录在控制器层装配（避免 OrderService 反向依赖售后模块） */
    @GetMapping("/{orderNo}")
    public Result<OrderVO> detail(@PathVariable String orderNo) {
        OrderVO vo = orderService.adminDetail(orderNo);
        vo.setAftersaleTickets(afterSaleService.ticketsOfOrder(vo.getId()));
        vo.setAftersalePending(vo.getAftersaleTickets().stream()
                .anyMatch(t -> "PENDING".equals(t.getStatus())));
        return Result.success(vo);
    }

    /** 查看收货人明文：原因至少 2 字；返回数据库原始值并写操作审计（审计不落明文） */
    @PostMapping("/{orderNo}/reveal-receiver")
    public Result<Map<String, Object>> revealReceiver(
            @PathVariable String orderNo,
            @RequestBody(required = false) Map<String, Object> body) {
        Object raw = body == null ? null : body.get("reason");
        return Result.success(orderService.adminRevealReceiver(
                UserContext.getUserId(), orderNo, raw == null ? null : String.valueOf(raw)));
    }

    /** 兼容 yyyy-MM-dd HH:mm:ss 与 yyyy-MM-dd；结束日期补到当天 23:59:59 */
    private LocalDateTime parseTime(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        try {
            if (s.length() == 10) {
                LocalDate d = LocalDate.parse(s);
                return endOfDay ? d.atTime(23, 59, 59) : d.atStartOfDay();
            }
            return LocalDateTime.parse(s.replace('T', ' '), DATE_TIME_FORMAT);
        } catch (Exception e) {
            throw new BizException("时间参数格式应为 yyyy-MM-dd HH:mm:ss 或 yyyy-MM-dd");
        }
    }
}
