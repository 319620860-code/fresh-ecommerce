package com.fresh.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * JSON 入参兼容层（P24 + 活动排期）。
 *
 * <p>库表用 TINYINT 表达布尔语义（{@code checked}、{@code anonymous}、{@code inColdZone}、
 * {@code isDefault}、{@code coldChainRequired} 等），Java 侧因此声明为 {@code Integer}。
 * 第三方调用方按 REST 习惯传 {@code true/false}，默认的 Jackson 整型解析器会抛
 * {@code InvalidFormatException}，表现为 400/500，属于「语义正确但类型不收」的对接摩擦。</p>
 *
 * <p>本配置注册一个宽容的 {@code Integer} 反序列化器，在<b>不改变存储模型</b>的前提下接受三种写法：</p>
 * <ul>
 *   <li>布尔字面量 {@code true / false} → {@code 1 / 0}</li>
 *   <li>字符串 {@code "true" / "false"}（Postman 表单里常见）→ {@code 1 / 0}</li>
 *   <li>数字与数字字符串 {@code 1 / "1"} → 原样解析；空串 → {@code null}</li>
 * </ul>
 *
 * <p>日期时间同理：{@code application.yml} 里的 {@code spring.jackson.date-format} 只作用于
 * 老的 {@code java.util.Date}，对 JSR-310 的 {@code LocalDateTime} 无效——真后端只认 ISO 的
 * {@code 2026-11-02T10:00:00}，而前端 el-date-picker 的 {@code value-format} 与演示镜像
 * （{@code parseTime} 把空格换成 T）都用 {@code 2026-11-02 10:00:00}。同一个「新建活动」表单
 * 在演示站能提交、在真后端会整单报「请求体格式错误」，属于两套实现收的入参不一样。
 * 这里把 {@code LocalDateTime} 也做成宽容解析：空格式、ISO 式、毫秒、带时区偏移、纯日期都收，
 * 解析不出来仍按 Jackson 语义报错，不静默兜底成当前时间。</p>
 *
 * <p>边界：非法字符串（如 {@code "abc"}）仍按 Jackson 默认策略报错，不做静默兜底，
 * 避免把真正的入参错误掩盖成业务成功；数字带小数时沿用 {@code getIntValue()} 的截断语义。</p>
 */
@Configuration
public class JacksonCompatConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer tolerantIntegerCustomizer() {
        return builder -> {
            SimpleModule module = new SimpleModule("tolerant-integer-module");
            TolerantIntegerDeserializer deserializer = new TolerantIntegerDeserializer();
            module.addDeserializer(Integer.class, deserializer);
            module.addDeserializer(LocalDateTime.class, new TolerantLocalDateTimeDeserializer());
            builder.modulesToInstall(module);
        };
    }

    /**
     * 日期时间宽容解析：{@code yyyy-MM-dd HH:mm:ss}（表单/镜像口径）与 ISO-8601 都收。
     */
    static class TolerantLocalDateTimeDeserializer extends JsonDeserializer<LocalDateTime> {

        @Override
        public LocalDateTime deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            if (p.currentToken() == JsonToken.VALUE_NULL) {
                return null;
            }
            String raw = p.getText() == null ? "" : p.getText().trim();
            if (raw.isEmpty()) {
                return null;
            }
            String iso = raw.replace(' ', 'T');
            try {
                if (iso.length() == 10) {
                    return LocalDate.parse(iso).atStartOfDay();
                }
                return LocalDateTime.parse(iso);
            } catch (DateTimeParseException e) {
                try {
                    return OffsetDateTime.parse(iso).toLocalDateTime();
                } catch (DateTimeParseException e2) {
                    return (LocalDateTime) ctxt.handleWeirdStringValue(LocalDateTime.class, raw,
                            "期望日期时间（YYYY-MM-DD HH:mm:ss 或 ISO-8601），实际收到 '%s'", raw);
                }
            }
        }
    }

    /**
     * 整型宽容解析：布尔字面量映射为 1/0，其余交由 Jackson 原生语义。
     */
    static class TolerantIntegerDeserializer extends JsonDeserializer<Integer> {

        @Override
        public Integer deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            JsonToken token = p.currentToken();
            if (token == JsonToken.VALUE_TRUE) {
                return 1;
            }
            if (token == JsonToken.VALUE_FALSE) {
                return 0;
            }
            if (token == JsonToken.VALUE_STRING) {
                String raw = p.getText().trim();
                if (raw.isEmpty()) {
                    return null;
                }
                if ("true".equalsIgnoreCase(raw)) {
                    return 1;
                }
                if ("false".equalsIgnoreCase(raw)) {
                    return 0;
                }
                try {
                    return Integer.valueOf(raw);
                } catch (NumberFormatException e) {
                    return (Integer) ctxt.handleWeirdStringValue(Integer.class, raw,
                            "期望整数（或 true/false），实际收到 '%s'", raw);
                }
            }
            if (token == JsonToken.VALUE_NUMBER_FLOAT) {
                // 1.5 这类小数若被静默截断成 1，用户以为下了 1.5 件、系统只记 1 件（红队 T8.0）
                double v = p.getDoubleValue();
                if (Double.isNaN(v) || Double.isInfinite(v) || v != Math.rint(v)) {
                    return (Integer) ctxt.handleWeirdNumberValue(Integer.class, v,
                            "整型入参不接受小数，实际收到 %s", p.getText());
                }
                return (int) v;
            }
            return p.getIntValue();
        }
    }
}
