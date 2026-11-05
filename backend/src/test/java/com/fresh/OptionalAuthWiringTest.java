package com.fresh;

import com.fresh.common.JwtUtils;
import com.fresh.common.UserContext;
import com.fresh.config.DataInitializer;
import com.fresh.config.DemoDataInitializer;
import com.fresh.service.PresaleService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 公开接口的「可选登录」装配回归。
 *
 * <p>秒杀/预售列表是公开路径（JWT 拦截器放行），若未注册到 OptionalAuthInterceptor，
 * 登录用户的 UserContext 为空，「我已抢 / 我已预约」会恒为 0。本测试用 MockMvc 打真实路由，
 * 在 Service 被调用时读取 UserContext 断言身份已被解析。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "jwt.secret=context-smoke-test-secret-0123456789abcdef",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:1/fresh_ecommerce",
        "spring.datasource.username=smoke",
        "spring.datasource.password=smoke",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "alert.enabled=false",
        "iot.mqtt.enabled=false",
        "payment.mq.enabled=false"
})
@AutoConfigureMockMvc
class OptionalAuthWiringTest {

    @MockitoBean
    private DataSource dataSource;
    @MockitoBean
    private DataInitializer dataInitializer;
    @MockitoBean
    private DemoDataInitializer demoDataInitializer;
    @MockitoBean
    private PresaleService presaleService;
    @MockitoBean
    private com.fresh.service.SeckillService seckillService;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JwtUtils jwtUtils;

    @Test
    @DisplayName("公开的预售详情：携带 token 时 UserContext 可解析到登录用户")
    void presaleDetailResolvesOptionalLogin() throws Exception {
        AtomicLong seen = new AtomicLong(-1);
        when(presaleService.detail(anyLong())).thenAnswer(inv -> {
            seen.set(UserContext.getUserId() == null ? -1 : UserContext.getUserId());
            return null;
        });
        String token = jwtUtils.generateToken(7L, "e2e", "USER");

        mockMvc.perform(get("/api/presales/1").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        assertEquals(7L, seen.get(), "OptionalAuth 未生效：预售接口读不到登录用户");
    }

    @Test
    @DisplayName("公开的秒杀列表：匿名访问不阻断")
    void seckillListAllowsAnonymous() throws Exception {
        when(seckillService.listActivities()).thenReturn(java.util.List.of());
        mockMvc.perform(get("/api/seckills")).andExpect(status().isOk());
    }
}
