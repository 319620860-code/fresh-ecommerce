package com.fresh.alert;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.entity.AlertDispatchLog;
import com.fresh.mapper.AlertDispatchLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 告警派发器：把一条 {@link AlertMessage} 扇出到所有启用的通道。
 *
 * <p>四条设计约束（都是生产上必须的）：</p>
 * <ol>
 *   <li><b>单通道隔离</b>：每个通道独立 try-catch，短信挂了不影响站内信；</li>
 *   <li><b>幂等去重</b>：{@code event_key + channel} 已有流水则跳过，
 *       避免每 5 分钟的扫描任务重复骚扰商家；</li>
 *   <li><b>配置驱动</b>：{@code alert.channels} 白名单决定实际生效的通道；</li>
 *   <li><b>全程不抛异常</b>：告警是旁路能力，绝不能因为推送失败回滚业务事务。</li>
 * </ol>
 *
 * <p>扩展点：当前为同步调用（站内信是本地 DB 写入，耗时可控）。
 * 接入短信 / Webhook 等外部通道后，应把本方法改为
 * {@code @Async("alertExecutor")} 或投递到消息队列，避免网络超时拖慢定时任务。</p>
 */
@Service
public class AlertDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AlertDispatcher.class);

    private static final int MAX_TITLE = 200;
    private static final int MAX_ERROR = 480;

    @Autowired
    private List<AlertChannel> channels;

    @Autowired
    private AlertDispatchLogMapper dispatchLogMapper;

    @Autowired
    private AlertProperties properties;

    /**
     * 派发告警。失败只记流水与日志，不向调用方抛出。
     */
    public void dispatch(AlertMessage msg) {
        if (msg == null || msg.getEventKey() == null || msg.getEventKey().isBlank()) {
            log.warn("[ALERT] 派发被忽略：eventKey 为空");
            return;
        }
        if (!properties.isEnabled()) {
            log.debug("[ALERT] 派发被忽略：alert.enabled=false");
            return;
        }
        for (AlertChannel channel : channels) {
            try {
                if (!channelEnabled(channel.name())) {
                    continue;
                }
                if (!channel.supports(msg.getEventType())) {
                    continue;
                }
                if (alreadyDispatched(msg.getEventKey(), channel.name())) {
                    continue;
                }
                dispatchOne(channel, msg);
            } catch (Exception e) {
                // 兜底：任何未被通道内部捕获的异常都不能外溢
                log.error("[ALERT] 通道 {} 异常 eventKey={}", channel.name(), msg.getEventKey(), e);
            }
        }
    }

    private void dispatchOne(AlertChannel channel, AlertMessage msg) {
        AlertDispatchLog record = new AlertDispatchLog();
        record.setEventKey(msg.getEventKey());
        record.setEventType(msg.getEventType() == null ? "GENERIC" : msg.getEventType());
        record.setChannel(channel.name());
        record.setTargetUserId(msg.getTargetUserId());
        record.setTargetAddr(targetAddrOf(channel.name(), msg));
        record.setTitle(truncate(msg.getTitle(), MAX_TITLE));
        record.setRetryCount(0);

        long start = System.currentTimeMillis();
        try {
            channel.send(msg);
            record.setStatus("SUCCESS");
            record.setLatencyMs((int) (System.currentTimeMillis() - start));
            log.info("[ALERT] 通道 {} 派发成功 eventKey={}", channel.name(), msg.getEventKey());
        } catch (Exception e) {
            record.setStatus("FAILED");
            record.setLatencyMs((int) (System.currentTimeMillis() - start));
            record.setErrorMsg(truncate(e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage(), MAX_ERROR));
            log.warn("[ALERT] 通道 {} 派发失败 eventKey={}", channel.name(), msg.getEventKey(), e);
        }
        try {
            dispatchLogMapper.insert(record);
        } catch (DuplicateKeyException ignored) {
            // 并发派发下的唯一键兜底
        }
    }

    private boolean channelEnabled(String name) {
        List<String> enabled = properties.getChannels();
        if (enabled == null || enabled.isEmpty()) {
            return "inbox".equals(name);
        }
        return enabled.stream().anyMatch(c -> c != null && c.trim().equalsIgnoreCase(name));
    }

    private boolean alreadyDispatched(String eventKey, String channel) {
        Long existed = dispatchLogMapper.selectCount(new LambdaQueryWrapper<AlertDispatchLog>()
                .eq(AlertDispatchLog::getEventKey, eventKey)
                .eq(AlertDispatchLog::getChannel, channel));
        return existed != null && existed > 0;
    }

    private String targetAddrOf(String channel, AlertMessage msg) {
        return switch (channel) {
            case "sms" -> msg.getPhone();
            case "email" -> msg.getEmail();
            default -> null;
        };
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
