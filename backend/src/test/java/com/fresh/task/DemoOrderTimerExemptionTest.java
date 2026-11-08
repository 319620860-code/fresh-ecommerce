package com.fresh.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.Order;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.OrderService;
import com.fresh.service.impl.LogisticsServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 剧本化演示单（单号 FDEMO 前缀）的定时器放行。两个自动任务都会把固定单号的演示锚点推走状态，
 * 而种子按单号判存不会再补回来：超时取消毁掉「待支付/去支付」，自动推进在启动 60 秒后就把
 * 冷链在途单推到已签收，连带抽掉 SLA 超时告警的依据。普通订单的行为必须保持不变。
 */
@ExtendWith(MockitoExtension.class)
class DemoOrderTimerExemptionTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderService orderService;
    @Mock
    private LogisticsTraceMapper traceMapper;
    /** OrderTimeoutTask 在超时取消前会先对账支付宝待支付单，缺这个桩会让整任务 NPE（与放行逻辑无关） */
    @Mock
    private com.fresh.service.PaymentService paymentService;

    @InjectMocks
    private OrderTimeoutTask orderTimeoutTask;
    @InjectMocks
    private LogisticsServiceImpl logisticsService;

    /**
     * autoProgress 用 LambdaUpdateWrapper 按方法引用解析列名，依赖 MyBatis-Plus 的全局 TableInfo 缓存。
     * 纯 Mockito 用例没有 Spring 容器，缓存恰好被别的测试类先灌满时才会绿 —— 显式初始化，去掉这种执行顺序依赖。
     */
    @BeforeEach
    void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), LogisticsTrace.class);
    }

    private Order order(String orderNo, String status, LocalDateTime when) {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo(orderNo);
        o.setStatus(status);
        o.setCreatedAt(when);
        o.setShipTime(when);
        o.setDeliveryType("COLD_CHAIN");
        o.setDeliveryMode("RIDER");
        return o;
    }

    @Test
    @DisplayName("待支付超时扫描：FDEMO 演示单不取消，普通单照常取消且不计入返回数")
    void timeoutScanSkipsDemoOrder() {
        LocalDateTime overdue = LocalDateTime.now().minusMinutes(40);
        when(orderMapper.selectList(any())).thenReturn(
                List.of(order("FDEMO0002CREA", "CREATED", overdue), order("F20261029000001", "CREATED", overdue)));
        ReflectionTestUtils.setField(orderTimeoutTask, "timeoutMinutes", 30L);

        int cancelled = orderTimeoutTask.cancelTimeout();

        assertEquals(1, cancelled);
        verify(orderService).systemCancel(eq("F20261029000001"), anyString());
        verify(orderService, never()).systemCancel(eq("FDEMO0002CREA"), anyString());
    }

    @Test
    @DisplayName("配送自动推进：FDEMO 在途演示单不追加轨迹节点、不置为已签收")
    void autoProgressSkipsDemoOrder() {
        when(orderMapper.selectList(any())).thenReturn(
                List.of(order("FDEMO0001SHIP", "SHIPPED", LocalDateTime.now().minusHours(3))));

        logisticsService.autoProgress();

        verifyNoInteractions(traceMapper);
        verify(orderMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("配送自动推进：普通在途单照常补轨迹并置为已签收")
    void autoProgressStillAdvancesNormalOrder() {
        when(orderMapper.selectList(any())).thenReturn(
                List.of(order("F20261029000002", "SHIPPED", LocalDateTime.now().minusHours(3))));
        when(traceMapper.selectList(any())).thenReturn(List.of());
        // 终态推进走 CAS：update 返回 0 时视为并发抢占失败、不落签收轨迹，这里模拟抢占成功
        when(orderMapper.update(any(), any())).thenReturn(1);

        logisticsService.autoProgress();

        verify(traceMapper, times(3)).insert(any(LogisticsTrace.class));
        verify(orderMapper).update(any(), any());
    }
}
