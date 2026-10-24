package com.fresh.controller;

import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.NotificationVO;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 站内信通知（用户级，全局铃铛使用）。
 *
 * <p>与商家端的 {@code /api/merchant/notifications} 的区别：这里是<b>按登录用户</b>取数，
 * 不绑定商家身份，因此普通买家、商家、管理员都能用同一个铃铛组件。</p>
 *
 * <p>该路径未列入 JwtInterceptor 白名单，天然要求登录；userId 全部由服务端
 * {@link UserContext} 提供，不接受前端传参，避免越权读取他人通知。</p>
 */
@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    @Autowired
    private NotificationService notificationService;

    /** 我的通知列表 */
    @GetMapping
    public Result<List<NotificationVO>> list(
            @RequestParam(required = false) Boolean unreadOnly,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "20") int limit) {
        return Result.success(notificationService.list(UserContext.getUserId(), unreadOnly, type, limit));
    }

    /** 未读数（铃铛红点，轻量轮询接口） */
    @GetMapping("/unread-count")
    public Result<Integer> unreadCount() {
        return Result.success(notificationService.unreadCount(UserContext.getUserId()));
    }

    /** 单条标记已读 */
    @PutMapping("/{id}/read")
    public Result<Void> read(@PathVariable Long id) {
        notificationService.markRead(id, UserContext.getUserId());
        return Result.success();
    }

    /** 全部标记已读 */
    @PutMapping("/read-all")
    public Result<Integer> readAll() {
        return Result.success(notificationService.markAllRead(UserContext.getUserId()));
    }
}
