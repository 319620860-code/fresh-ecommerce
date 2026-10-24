package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PaymentVO;
import com.fresh.service.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * 支付接口（需登录；MOCK 模拟渠道演示完整支付链路）。
 */
@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    @Autowired
    private PaymentService paymentService;

    /** 创建支付单（返回模拟二维码链接 codeUrl） */
    @PostMapping("/create")
    public Result<PaymentVO> create(@RequestBody @Valid CreatePayForm form) {
        return Result.success(paymentService.create(currentUserId(), form.getOrderId()));
    }

    /** 模拟支付成功确认（演示用：置成功、订单已支付、扣库存） */
    @PostMapping("/{payNo}/confirm")
    public Result<PaymentVO> confirm(@PathVariable String payNo) {
        return Result.success(paymentService.confirmMock(currentUserId(), payNo));
    }

    /** 查询支付单状态 */
    @GetMapping("/{payNo}")
    public Result<PaymentVO> get(@PathVariable String payNo) {
        return Result.success(paymentService.getByPayNo(currentUserId(), payNo));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    @Data
    public static class CreatePayForm {
        @NotNull(message = "订单不能为空")
        private Long orderId;
    }
}
