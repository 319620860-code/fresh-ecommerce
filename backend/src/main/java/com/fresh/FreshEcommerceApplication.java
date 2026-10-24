package com.fresh;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * B2C 生鲜电商平台启动类。
 *
 * 系统分为用户端、商家管理端、平台管理端三大模块，聚焦生鲜行业特性：
 * 时效性、易损耗、需冷链配送，提供新鲜度分级、临期折扣提醒、
 * 冷链配送区域限制、库存智能预警等特色功能。
 */
@SpringBootApplication
@EnableScheduling
public class FreshEcommerceApplication {

    public static void main(String[] args) {
        SpringApplication.run(FreshEcommerceApplication.class, args);
    }
}
