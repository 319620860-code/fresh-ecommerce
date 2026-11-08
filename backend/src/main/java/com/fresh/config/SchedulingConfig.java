package com.fresh.config;

import com.fresh.common.ScheduleZone;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;

import java.util.TimeZone;

/**
 * 启动时把 JVM 默认时区对齐到业务时区。
 *
 * <p>Spring 的 cron 在未显式声明 {@code zone} 时使用 JVM 默认时区，
 * 任务代码里的 {@code LocalDate.now()/LocalDateTime.now()} 也取 JVM 默认时区。
 * 容器默认 UTC 时，02:10 的秒杀对账会落到前一天、订单超时截止时间会偏移 8 小时。
 * 这里统一锚定到 Asia/Shanghai，与 JDBC serverTimezone、Jackson time-zone 保持一致。</p>
 */
@Configuration
public class SchedulingConfig {

    private static final Logger log = LoggerFactory.getLogger(SchedulingConfig.class);

    @PostConstruct
    void alignSchedulerTimeZone() {
        if (!ScheduleZone.ZONE.getId().equals(TimeZone.getDefault().getID())) {
            TimeZone.setDefault(TimeZone.getTimeZone(ScheduleZone.ZONE));
            log.info("JVM 默认时区已对齐为 {}", ScheduleZone.ZONE.getId());
        }
    }
}
