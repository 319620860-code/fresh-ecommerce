package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.InvoiceForm;
import com.fresh.entity.Invoice;
import com.fresh.service.InvoiceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 电子发票接口（用户端，P3-3）。
 */
@RestController
@RequestMapping("/api/invoices")
public class InvoiceController {

    @Autowired
    private InvoiceService invoiceService;

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("未登录");
        }
        return userId;
    }

    /** 申请开票（已支付且未全额退款的订单） */
    @PostMapping
    public Result<Invoice> apply(@RequestBody InvoiceForm form) {
        return Result.success(invoiceService.apply(currentUserId(), form));
    }

    /** 我的发票列表 */
    @GetMapping("/my")
    public Result<List<Invoice>> mine() {
        return Result.success(invoiceService.listMine(currentUserId()));
    }

    /** 查某订单的有效发票（无则 data 为 null，前端据此决定是否显示「已开票」） */
    @GetMapping("/order/{orderNo}")
    public Result<Invoice> byOrder(@PathVariable String orderNo) {
        return Result.success(invoiceService.byOrderNo(currentUserId(), orderNo));
    }
}
