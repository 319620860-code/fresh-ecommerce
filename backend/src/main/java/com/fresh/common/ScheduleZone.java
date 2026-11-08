package com.fresh.common;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 定时任务统一时区。
 *
 * <p>业务日切、JDBC {@code serverTimezone}、Jackson 输出都以 Asia/Shanghai 为准。
 * 凌晨 02:10 / 03:30 这类跨天任务如果直接使用 JVM 默认时区，
 * UTC 部署时会被算到前一天，因此调度侧统一走这里。</p>
 */
public final class ScheduleZone {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private ScheduleZone() {
    }

    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }
}
