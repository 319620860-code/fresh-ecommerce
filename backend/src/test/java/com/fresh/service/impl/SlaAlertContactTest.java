package com.fresh.service.impl;

import com.fresh.dto.SlaAlertVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.SlaAlert;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.SlaAlertMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SLA 告警列表补收货人联系方式：商家在告警行即可联系用户，
 * 订单缺失时字段为空而不是整条告警丢失。
 */
@ExtendWith(MockitoExtension.class)
class SlaAlertContactTest {

    @Mock private SlaAlertMapper slaAlertMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private MerchantMapper merchantMapper;

    private SlaAlertServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SlaAlertServiceImpl();
        ReflectionTestUtils.setField(service, "slaAlertMapper", slaAlertMapper);
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "merchantMapper", merchantMapper);
    }

    @Test
    @DisplayName("商家列表带出收货人姓名与电话")
    void merchantListIncludesReceiverContact() {
        when(merchantMapper.selectOne(any())).thenReturn(merchant(1L));
        when(slaAlertMapper.selectList(any())).thenReturn(List.of(alert(2L, 9L, "FDEMO0001SHIP")));
        Order order = new Order();
        order.setId(9L);
        order.setReceiverName("鲜达用户");
        order.setReceiverPhone("13800000003");
        when(orderMapper.selectBatchIds(anyCollection())).thenReturn(List.of(order));

        List<SlaAlertVO> list = service.merchantList(7L, "PENDING");

        assertEquals(1, list.size());
        // 商家端默认脱敏（与 Mock 同口径）：姓名留姓氏，手机留前三后四
        assertEquals("鲜**", list.get(0).getReceiverName());
        assertEquals("138****0003", list.get(0).getReceiverPhone());
        assertEquals("FDEMO0001SHIP", list.get(0).getOrderNo());
    }

    @Test
    @DisplayName("订单不存在时保留告警，联系方式为空")
    void missingOrderKeepsAlertWithNullContact() {
        when(merchantMapper.selectOne(any())).thenReturn(merchant(1L));
        when(slaAlertMapper.selectList(any())).thenReturn(List.of(alert(3L, 99L, "FDEMO9999")));
        when(orderMapper.selectBatchIds(anyCollection())).thenReturn(List.of());

        List<SlaAlertVO> list = service.merchantList(7L, null);

        assertEquals(1, list.size());
        assertNull(list.get(0).getReceiverPhone());
        assertNull(list.get(0).getReceiverName());
    }

    @Test
    @DisplayName("无告警时不发起订单批量查询")
    void emptyAlertsSkipOrderQuery() {
        when(merchantMapper.selectOne(any())).thenReturn(merchant(1L));
        when(slaAlertMapper.selectList(any())).thenReturn(List.of());

        List<SlaAlertVO> list = service.merchantList(7L, null);

        assertEquals(0, list.size());
        verify(orderMapper, never()).selectBatchIds(anyCollection());
    }

    private static Merchant merchant(Long id) {
        Merchant m = new Merchant();
        m.setId(id);
        return m;
    }

    private static SlaAlert alert(Long id, Long orderId, String orderNo) {
        SlaAlert a = new SlaAlert();
        a.setId(id);
        a.setOrderId(orderId);
        a.setOrderNo(orderNo);
        a.setMerchantId(1L);
        a.setExpectedArrivalTime(LocalDateTime.now().minusMinutes(30));
        a.setOverdueMinutes(30L);
        a.setStatus("PENDING");
        a.setCreatedAt(LocalDateTime.now());
        return a;
    }
}
