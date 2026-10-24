package com.fresh.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 密码加密配置：BCrypt（自适应哈希，自带盐值）。
 * 仅使用 spring-security-crypto 的加密能力，不引入 Security 过滤器链。
 */
@Configuration
public class CryptoConfig {

    @Bean
    public BCryptPasswordEncoder bCryptPasswordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
