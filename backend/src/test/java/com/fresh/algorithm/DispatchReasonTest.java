package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.fresh.algorithm.RiderCapacity.Reason;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 派单失败原因分类单测：决定「继续每分钟补派」还是「降级平台运力 / 关单退款终态」。
 * 结构性原因若被当成运力波动无限重试，已支付单会永久挂在待发货。
 */
class DispatchReasonTest {

    @Test
    @DisplayName("运力波动类原因可恢复，继续由自动补派任务重试")
    void transientReasonsAreRecoverable() {
        assertTrue(Reason.ALL_OFFLINE.recoverable());
        assertTrue(Reason.ALL_FULL.recoverable());
        assertTrue(Reason.NO_COORDINATE.recoverable());
    }

    @Test
    @DisplayName("结构性原因不重派：超服务半径 / 本店无骑手须降级或退款")
    void structuralReasonsAreNotRecoverable() {
        assertFalse(Reason.OUT_OF_RADIUS.recoverable());
        assertFalse(Reason.NO_RIDER_POOL.recoverable());
    }

    @Test
    @DisplayName("已派单的成功原因不落在失败分支上")
    void assignedReasonsAreNotRecoverable() {
        assertFalse(Reason.ASSIGNED.recoverable());
        assertFalse(Reason.ASSIGNED_AT_RISK.recoverable());
    }
}
