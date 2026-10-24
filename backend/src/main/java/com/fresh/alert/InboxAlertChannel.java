package com.fresh.alert;

import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 站内信通道（底座通道，始终启用）。
 *
 * <p>所有告警都先落站内信：即使短信 / Webhook 全部失败，用户仍然能在铃铛里看到，
 * 这就是「站内信做底座、外部通道做旁路」的意义。</p>
 */
@Component
public class InboxAlertChannel implements AlertChannel {

    // 与 notification 表列宽严格对齐，否则超长会直接 SQL 报错
    private static final int MAX_TYPE = 30;
    private static final int MAX_TITLE = 100;
    private static final int MAX_CONTENT = 500;

    @Autowired
    private NotificationService notificationService;

    @Override
    public String name() {
        return "inbox";
    }

    @Override
    public void send(AlertMessage msg) {
        if (msg.getTargetUserId() == null) {
            throw new IllegalStateException("站内信通道缺少接收人 targetUserId");
        }
        String type = msg.getEventType() == null ? "SYSTEM" : msg.getEventType();
        notificationService.create(
                msg.getTargetUserId(),
                truncate(type, MAX_TYPE),
                truncate(msg.getTitle(), MAX_TITLE),
                truncate(msg.getContent(), MAX_CONTENT),
                msg.getEventKey(),
                msg.getLink());
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
