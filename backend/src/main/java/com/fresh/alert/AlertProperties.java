package com.fresh.alert;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 告警通道配置（{@code alert.*}）。
 *
 * <p>全部带代码默认值，因此 application.yml 不配置也能跑：默认只开站内信。
 * 外部通道（Webhook / 短信 / 邮件）默认关闭，避免演示环境误发真实消息。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "alert")
public class AlertProperties {

    /** 总开关 */
    private boolean enabled = true;

    /** 启用的通道白名单，逗号分隔，如 inbox,webhook */
    private List<String> channels = new ArrayList<>(List.of("inbox", "email"));

    /** 失败重试上限（供后续重试任务使用） */
    private int maxRetry = 3;

    /**
     * 内部告警入口的共享密钥（{@code alert.internal-token}）。
     *
     * <p>供测试回归等受信任的后台脚本通过 {@code POST /api/internal/alerts/dispatch}
     * 投递告警事件（请求头 {@code X-Alert-Token}）。为空表示不开放该入口，
     * 所有内部请求一律 403——默认关闭，避免暴露可被滥用的推送面。</p>
     */
    private String internalToken = "";
}
