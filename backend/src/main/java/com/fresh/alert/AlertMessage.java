package com.fresh.alert;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 告警消息（通道无关的统一载荷）。
 *
 * <p>业务侧只负责组装这个对象并交给 {@link AlertDispatcher}，
 * 具体走站内信、短信、Webhook 还是邮件，由通道实现自行决定，
 * 业务代码不需要知道任何通道细节。</p>
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AlertMessage {

    /** 业务幂等键，如 SLA_ALERT:123 —— 同一 eventKey + 通道只派发一次 */
    private String eventKey;

    /** 事件类型：SLA_ALERT / STOCK_LOW / COUPON_EXPIRE ... */
    private String eventType;

    /** 站内信接收人（用户 id） */
    private Long targetUserId;

    /** 所属商家 id（外部通道按商家路由时使用） */
    private Long merchantId;

    /** 短信接收手机号（未启用短信通道时可为空） */
    private String phone;

    /** 邮件接收地址（未启用邮件通道时可为空） */
    private String email;

    /** 告警标题 */
    private String title;

    /** 告警正文 */
    private String content;

    /** 点击跳转的站内路由，如 /merchant/orders */
    private String link;
}
