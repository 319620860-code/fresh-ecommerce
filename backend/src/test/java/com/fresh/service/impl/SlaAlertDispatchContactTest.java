package com.fresh.service.impl;

import com.fresh.alert.AlertDispatcher;
import com.fresh.alert.AlertMessage;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.SlaAlert;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.SlaAlertMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SLA 告警派发点的联系方式填充测试：
 * 派发前必须把商家账号档案里的手机号/邮箱带进 {@link AlertMessage}，
 * 否则短信/邮件通道会因缺联系方式而整体 FAILED（站内信不受影响）。
 *
 * <p>派发器用手写捕获替身（子类覆写 dispatch）而非 Mockito mock：
 * 保持测试对具体类的零框架依赖，也规避内联 mock 对 JDK 版本的敏感性。</p>
 */
@ExtendWith(MockitoExtension.class)
class SlaAlertDispatchContactTest {

    /** 捕获型派发替身：记录收到的告警消息。 */
    static class CapturingDispatcher extends AlertDispatcher {
        final List<AlertMessage> captured = new ArrayList<>();

        @Override
        public void dispatch(AlertMessage msg) {
            captured.add(msg);
        }
    }

    @Mock
    private SlaAlertMapper slaAlertMapper;
    @Mock
    private OrderMapper orderMapper;
    @Mock
    private MerchantMapper merchantMapper;
    @Mock
    private UserMapper userMapper;

    private final CapturingDispatcher alertDispatcher = new CapturingDispatcher();
    private SlaAlertServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SlaAlertServiceImpl();
        ReflectionTestUtils.setField(service, "slaAlertMapper", slaAlertMapper);
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "merchantMapper", merchantMapper);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        ReflectionTestUtils.setField(service, "alertDispatcher", alertDispatcher);
    }

    @Test
    @DisplayName("超时订单生成告警时，AlertMessage 应带上商家账号的手机号与邮箱")
    void dispatchCarriesContactInfo() {
        Order order = new Order();
        order.setId(100L);
        order.setOrderNo("F20261022001");
        order.setMerchantId(7L);
        order.setStatus("SHIPPED");
        order.setExpectedArrivalTime(LocalDateTime.now().minusMinutes(30));
        when(orderMapper.selectList(any())).thenReturn(List.of(order));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);

        Merchant merchant = new Merchant();
        merchant.setId(7L);
        merchant.setUserId(42L);
        when(merchantMapper.selectById(7L)).thenReturn(merchant);

        User owner = new User();
        owner.setId(42L);
        owner.setPhone("13800138000");
        owner.setEmail("boss@example.com");
        when(userMapper.selectById(42L)).thenReturn(owner);

        int created = service.scan();

        assertEquals(1, created, "应生成 1 条 SLA 告警");
        assertEquals(1, alertDispatcher.captured.size(), "应派发 1 条告警");
        AlertMessage msg = alertDispatcher.captured.get(0);
        assertEquals("SLA_ALERT:100", msg.getEventKey());
        assertEquals(42L, msg.getTargetUserId());
        assertEquals("13800138000", msg.getPhone());
        assertEquals("boss@example.com", msg.getEmail());
    }

    @Test
    @DisplayName("商家账号不存在时告警仍生成，仅跳过派发（不因通知失败影响业务）")
    void missingOwnerSkipsDispatchOnly() {
        Order order = new Order();
        order.setId(101L);
        order.setOrderNo("F20261022002");
        order.setMerchantId(8L);
        order.setStatus("SHIPPED");
        order.setExpectedArrivalTime(LocalDateTime.now().minusMinutes(15));
        when(orderMapper.selectList(any())).thenReturn(List.of(order));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);
        when(merchantMapper.selectById(8L)).thenReturn(null);

        int created = service.scan();

        assertEquals(1, created, "告警生成不受通知链路影响");
        assertEquals(0, alertDispatcher.captured.size(), "无账号归属时应跳过派发");
    }

    @Test
    @DisplayName("已有告警的订单不重复生成、不重复派发")
    void existingAlertNotRedispatched() {
        Order order = new Order();
        order.setId(102L);
        order.setOrderNo("F20261022003");
        order.setMerchantId(7L);
        order.setStatus("SHIPPED");
        order.setExpectedArrivalTime(LocalDateTime.now().minusMinutes(45));
        when(orderMapper.selectList(any())).thenReturn(List.of(order));
        when(slaAlertMapper.selectCount(any())).thenReturn(1L);

        int created = service.scan();

        assertEquals(0, created);
        assertEquals(0, alertDispatcher.captured.size());
        verify(slaAlertMapper, never()).insert(any(SlaAlert.class));
    }
}
