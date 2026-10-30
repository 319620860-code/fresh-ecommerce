package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.service.GreenService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 绿色账本（需登录）：惜食减碳贡献与绿积分记录 */
@RestController
@RequestMapping("/api/member")
public class GreenController {

    @Autowired
    private GreenService greenService;

    @GetMapping("/green")
    public Result<Map<String, Object>> green() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(greenService.summary(userId));
    }
}
