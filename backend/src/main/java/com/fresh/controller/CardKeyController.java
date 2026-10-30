package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.CardKeyRedeemVO;
import com.fresh.dto.CardKeyVO;
import com.fresh.service.CardKeyService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户端卡密兑换。需登录（/api/** 默认走 JwtInterceptor），
 * 兑换 IP 入审计字段，供后台追溯异常集中兑换。
 */
@RestController
@RequestMapping("/api/card-keys")
public class CardKeyController {

    @Autowired
    private CardKeyService cardKeyService;

    /** 兑换卡密 */
    @PostMapping("/redeem")
    public Result<CardKeyRedeemVO> redeem(@RequestBody @Valid RedeemForm form, HttpServletRequest request) {
        return Result.success(cardKeyService.redeem(currentUserId(), form.getCode(), request.getRemoteAddr()));
    }

    /** 我的兑换记录 */
    @GetMapping("/records")
    public Result<List<CardKeyVO>> records() {
        return Result.success(cardKeyService.myRecords(currentUserId()));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    /** 兑换表单 */
    @Data
    public static class RedeemForm {
        @NotBlank(message = "请填写卡密")
        private String code;
    }
}
