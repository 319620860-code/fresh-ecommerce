package com.fresh.alert;

/**
 * 告警通道 SPI。
 *
 * <p>新增一个通道只需：实现本接口 + 加 {@code @Component} + 在
 * {@code alert.channels} 白名单里加上通道名，业务代码零改动。
 * 这与项目里 {@code SmsService}（Mock / 腾讯云 / cloud-service 三实现，按 sms.provider 切换）的思路一致。</p>
 *
 * <p>约定：{@link #send} 允许抛异常，由 {@link AlertDispatcher} 捕获并记入派发流水，
 * 因此单个通道故障不会影响其他通道，也不会中断业务流程。</p>
 */
public interface AlertChannel {

    /** 通道名，与 {@code alert.channels} 配置项对应：inbox / sms / webhook / email */
    String name();

    /** 是否处理该事件类型（默认全量支持，可覆写做精细化路由） */
    default boolean supports(String eventType) {
        return true;
    }

    /** 发送；失败抛异常即可 */
    void send(AlertMessage msg) throws Exception;
}
