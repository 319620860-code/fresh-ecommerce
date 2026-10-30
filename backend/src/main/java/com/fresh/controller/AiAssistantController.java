package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.AiAskForm;
import com.fresh.service.AiAssistantService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 站内 AI 问答（需登录）：规则引擎回答保鲜/配送/售后/优惠类问题。
 * 会话不落库——上下文由客户端按 sessionId / questionId / entry / productId / orderNo 回传。
 */
@RestController
@RequestMapping("/api/ai")
public class AiAssistantController {

    @Autowired
    private AiAssistantService aiAssistantService;

    @PostMapping("/ask")
    public Result<Map<String, Object>> ask(@RequestBody @Valid AiAskForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(aiAssistantService.ask(userId, form.getQuestion(), form.getEntry(),
                form.getProductId(), form.getOrderNo(), form.getSessionId(), form.getQuestionId()));
    }
}
