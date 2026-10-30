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

/**
 * JSON 入参兼容层（P24）。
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
            builder.modulesToInstall(module);
        };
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
