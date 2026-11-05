package com.fresh.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.OrderService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M4：超时订单扫描健壮性 —— 单笔失败只记日志并继续，且对账已拆出独立任务。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderTimeoutTaskRobustnessTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderService orderService;

    @InjectMocks
    private OrderTimeoutTask task;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        ReflectionTestUtils.setField(task, "timeoutMinutes", 30L);
    }

    private Order order(String orderNo) {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo(orderNo);
        o.setStatus("CREATED");
        o.setCreatedAt(LocalDateTime.now().minusMinutes(40));
        return o;
    }

    @Test
    @DisplayName("单笔取消抛异常不影响后续订单，返回数只统计成功单")
    void singleFailureDoesNotAbortRound() {
        when(orderMapper.selectList(any())).thenReturn(List.of(order("A0001"), order("B0002")));
        doThrow(new RuntimeException("boom")).when(orderService).systemCancel(eq("A0001"), anyString());

        int cancelled = task.cancelTimeout();

        assertEquals(1, cancelled);
        verify(orderService).systemCancel(eq("B0002"), anyString());
    }

    @Test
    @DisplayName("支付对账已从超时扫描中拆出")
    void reconcileIsIndependentTask() {
        assertFalse(Arrays.stream(OrderTimeoutTask.class.getDeclaredFields())
                .anyMatch(f -> f.getType().getName().contains("PaymentService")),
                "OrderTimeoutTask 不应再依赖 PaymentService");
    }
}
