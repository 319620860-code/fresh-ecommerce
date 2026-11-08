package com.fresh.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.InviteService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.RiderCapacityService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 自动确认收货的结算闭环：结算失败必须回退状态并继续处理后续订单，避免「已完成但未入账」。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AutoReceiveTaskSettlementTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private MerchantFundService merchantFundService;
    @Mock
    private RiderCapacityService riderCapacityService;
    @Mock
    private InviteService inviteService;

    @InjectMocks
    private AutoReceiveTask task;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        ReflectionTestUtils.setField(task, "autoReceiveDays", 7L);
        ReflectionTestUtils.setField(task, "batchSize", 200);
    }

    private Order delivered(long id, String orderNo, long userId, long riderId) {
        Order order = new Order();
        order.setId(id);
        order.setOrderNo(orderNo);
        order.setStatus("DELIVERED");
        order.setReceiveTime(LocalDateTime.now().minusDays(8));
        order.setUpdatedAt(LocalDateTime.now().minusDays(8));
        order.setUserId(userId);
        order.setRiderId(riderId);
        return order;
    }

    @Test
    @DisplayName("结算失败回退 DELIVERED、不释放运力，后续订单继续结算")
    void settlementFailureRevertsAndContinues() {
        Order a = delivered(1L, "A0001", 11L, 101L);
        Order b = delivered(2L, "B0002", 12L, 102L);
        when(orderMapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        doThrow(new RuntimeException("db down")).when(merchantFundService).settleOrder(a);

        int confirmed = task.autoConfirm();

        assertEquals(1, confirmed, "只有结算成功的 B 计入完成数");
        verify(merchantFundService, times(2)).settleOrder(any());
        // 两次 CAS 置 COMPLETED + 一次失败回退 DELIVERED
        verify(orderMapper, times(3)).update(isNull(), any());
        verify(riderCapacityService, never()).release(101L);
        verify(inviteService, never()).rewardOnFirstCompleted(11L);

        InOrder order = inOrder(merchantFundService, riderCapacityService);
        order.verify(merchantFundService).settleOrder(b);
        order.verify(riderCapacityService).release(102L);
        verify(inviteService).rewardOnFirstCompleted(12L);
    }
}
