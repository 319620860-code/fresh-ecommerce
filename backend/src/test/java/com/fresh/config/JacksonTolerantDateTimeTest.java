package com.fresh.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 日期时间入参宽容解析单测（与镜像 routes/merchant.js 的 parseTime 同一判据）。
 *
 * <p>前端 el-date-picker 的 value-format 与演示镜像都用 {@code yyyy-MM-dd HH:mm:ss}，
 * 而 Jackson 默认的 JSR-310 解析器只认 ISO 的 {@code T} 分隔写法——同一份「新建活动」请求
 * 在演示站能提交、在真后端整单报「请求体格式错误」。这里钉住两侧都收的四种写法，
 * 并钉住「乱写的日期时间仍然报错」：宽容不等于兜底成当前时间。</p>
 */
class JacksonTolerantDateTimeTest {

    private final ObjectMapper om = build();

    private static ObjectMapper build() {
        ObjectMapper m = new ObjectMapper();
        SimpleModule module = new SimpleModule("tolerant-datetime-test");
        module.addDeserializer(LocalDateTime.class,
                new JacksonCompatConfig.TolerantLocalDateTimeDeserializer());
        m.registerModule(module);
        return m;
    }

    /** 公共字段即可被 Jackson 写入，不必引 Jackson 的 JDK8 模块（本测只验反序列化） */
    public static class Holder {
        public LocalDateTime startTime;
    }

    private LocalDateTime read(String json) throws Exception {
        return om.readValue("{\"startTime\":" + json + "}", Holder.class).startTime;
    }

    @Test
    @DisplayName("空格分隔（前端表单与镜像口径）与 ISO 的 T 分隔解析到同一时刻")
    void acceptsBothSeparators() throws Exception {
        LocalDateTime want = LocalDateTime.of(2026, 11, 2, 10, 0, 0);
        assertEquals(want, read("\"2026-11-02 10:00:00\""));
        assertEquals(want, read("\"2026-11-02T10:00:00\""));
        assertEquals(want, read("\"2026-11-02 10:00:00.000\""));
    }

    @Test
    @DisplayName("秒可省略、纯日期落到当天零点、带时区偏移取本地部分")
    void acceptsShortForms() throws Exception {
        assertEquals(LocalDateTime.of(2026, 11, 2, 10, 30), read("\"2026-11-02 10:30\""));
        assertEquals(LocalDateTime.of(2026, 11, 2, 0, 0), read("\"2026-11-02\""));
        assertEquals(LocalDateTime.of(2026, 11, 2, 10, 0), read("\"2026-11-02T10:00:00+08:00\""));
    }

    @Test
    @DisplayName("空串与 null 都归为 null（留空＝不排期，不能悄悄变成当前时间）")
    void blankMeansNull() throws Exception {
        assertEquals(null, read("\"\""));
        assertEquals(null, read("\"   \""));
        assertEquals(null, read("null"));
    }

    @Test
    @DisplayName("解析不出来仍按 Jackson 语义报错，不静默兜底")
    void rejectsGarbage() {
        assertThrows(MismatchedInputException.class, () -> read("\"明天下午三点\""));
        assertThrows(MismatchedInputException.class, () -> read("\"2026-13-45 99:99:99\""));
    }
}
