package com.fresh.task;

import com.fresh.service.PaymentService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M4：对账独立任务只负责委托 PaymentService，异常不向外抛（由下一轮重试）。
 */
@ExtendWith(MockitoExtension.class)
class PaymentReconcileTaskTest {

    @Mock
    private PaymentService paymentService;

    @InjectMocks
    private PaymentReconcileTask task;

    @Test
    @DisplayName("对账任务委托 reconcilePendingAlipay")
    void delegatesToPaymentService() {
        when(paymentService.reconcilePendingAlipay()).thenReturn(Map.of("checked", 0, "settled", 0));

        task.reconcile();

        verify(paymentService).reconcilePendingAlipay();
    }

    @Test
    @DisplayName("对账异常不打断调度")
    void swallowException() {
        when(paymentService.reconcilePendingAlipay()).thenThrow(new RuntimeException("channel down"));

        assertDoesNotThrow(task::reconcile);
    }
}
