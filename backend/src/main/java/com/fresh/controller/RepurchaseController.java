package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.service.RepurchaseReminderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户侧补货提醒接口（需登录）。
 *
 * <p>与运营侧定时扫描（{@code RepurchaseReminderTask}）共用同一服务，但这里按 SKU 返回
 * 首页「该补货了」卡片所需的明细；userId 只从登录态读取，不接受前端传入。</p>
 */
@RestController
@RequestMapping("/api/repurchase")
public class RepurchaseController {

    @Autowired
    private RepurchaseReminderService repurchaseReminderService;

    /** 按购买节奏算出的待补货商品清单 */
    @GetMapping("/reminders")
    public Result<Map<String, Object>> reminders() {
        Long userId = requireUserId();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reminders", repurchaseReminderService.listForUser(userId));
        data.put("advanceDays", RepurchaseReminderService.ADVANCE_DAYS);
        return Result.success(data);
    }

    /** 推送补货提醒站内信（bizNo 幂等，可重复调用） */
    @PostMapping("/reminders/notify")
    public Result<Map<String, Object>> notifyReminders() {
        Long userId = requireUserId();
        int created = repurchaseReminderService.notifyForUser(userId);
        int total = repurchaseReminderService.listForUser(userId).size();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", created);
        data.put("total", total);
        return Result.success(data);
    }

    private Long requireUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }
}
