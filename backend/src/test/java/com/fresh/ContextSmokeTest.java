package com.fresh;

import com.fresh.config.DataInitializer;
import com.fresh.config.DemoDataInitializer;
import com.fresh.service.ColdChainService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.OrderService;
import com.fresh.service.PaymentService;
import com.fresh.service.PlatformDeliveryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上下文冒烟：只装配 Spring 上下文，不连真实库。
 *
 * <p>背景：订单服务拆分、平台运力/提现/跨店合单等改造多次新增 Bean 与依赖注入，
 * 单元测试全部用 mock，一旦漏注入或出现循环依赖，只有真机启动才会暴露。
 * 本测试用 mock DataSource 替换自动配置数据源，并屏蔽两个 CommandLineRunner 灌数逻辑，
 * 在 CI 里即可捕获「Bean 装配失败 / 循环依赖 / 缺配置项」。</p>
 *
 * <p>不启动 Web 容器、不连 MySQL，也不产生演示数据。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "jwt.secret=context-smoke-test-secret-0123456789abcdef",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:1/fresh_ecommerce",
        "spring.datasource.username=smoke",
        "spring.datasource.password=smoke",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "logging.file.name=target/context-smoke.log",
        "alert.enabled=false",
        "iot.mqtt.enabled=false",
        "payment.mq.enabled=false"
})
class ContextSmokeTest {

    /** 不连真实库：用 mock 替换自动配置的 Hikari 数据源 */
    @MockitoBean
    private DataSource dataSource;

    /** 屏蔽启动灌数（会读写真实库），只验证装配 */
    @MockitoBean
    private DataInitializer dataInitializer;
    @MockitoBean
    private DemoDataInitializer demoDataInitializer;

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("Spring 上下文装配完成且关键服务 Bean 可解析")
    void contextLoadsWithCoreBeans() {
        assertNotNull(context.getBean(OrderService.class));
        assertNotNull(context.getBean(PaymentService.class));
        assertNotNull(context.getBean(MerchantFundService.class));
        assertNotNull(context.getBean(ColdChainService.class));
        assertNotNull(context.getBean(PlatformDeliveryService.class));
        assertTrue(context.getBeanDefinitionCount() > 100,
                "Bean 数量异常：" + context.getBeanDefinitionCount());
    }
}
