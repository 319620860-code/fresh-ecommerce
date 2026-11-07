package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 线下营业时段规则单元测试：校时 + 到店状态 + 空值不回退线上时段。
 */
class StoreHoursRulesTest {

    private static final LocalTime OPEN_09 = LocalTime.of(9, 0);
    private static final LocalTime CLOSE_21 = LocalTime.of(21, 0);

    @Test
    @DisplayName("正例：09:00–21:00 合法，展示为 09:00–21:00")
    void validPair() {
        assertNull(StoreHoursRules.validationError(OPEN_09, CLOSE_21));
        assertEquals("09:00–21:00", StoreHoursRules.hoursText(OPEN_09, CLOSE_21));
    }

    @Test
    @DisplayName("负对照：只填开始或只填结束均不合法")
    void halfPairRejected() {
        assertFalse(StoreHoursRules.isComplete(OPEN_09, null));
        assertEquals(StoreHoursRules.ERROR_PAIR, StoreHoursRules.validationError(OPEN_09, null));
        assertEquals(StoreHoursRules.ERROR_PAIR, StoreHoursRules.validationError(null, CLOSE_21));
    }

    @Test
    @DisplayName("负对照：开始等于或晚于结束均不合法")
    void orderRejected() {
        assertEquals(StoreHoursRules.ERROR_ORDER, StoreHoursRules.validationError(CLOSE_21, OPEN_09));
        assertEquals(StoreHoursRules.ERROR_ORDER, StoreHoursRules.validationError(OPEN_09, OPEN_09));
    }

    @Test
    @DisplayName("负对照：线下时段为空时展示「以门店公告为准」，不得复用线上时段")
    void emptyFallsBackToNotice() {
        assertEquals(StoreHoursRules.NOTICE_UNKNOWN, StoreHoursRules.hoursText(null, null));
        assertEquals(StoreHoursRules.UNKNOWN, StoreHoursRules.openStatus(null, null, LocalTime.NOON));
    }

    @Test
    @DisplayName("到店状态：09:00–21:00 内为 OPEN，之外为 CLOSED")
    void offlineOpenStatus() {
        assertEquals(StoreHoursRules.OPEN, StoreHoursRules.openStatus(OPEN_09, CLOSE_21, LocalTime.of(12, 0)));
        assertEquals(StoreHoursRules.CLOSED, StoreHoursRules.openStatus(OPEN_09, CLOSE_21, LocalTime.of(8, 30)));
        assertEquals(StoreHoursRules.CLOSED, StoreHoursRules.openStatus(OPEN_09, CLOSE_21, LocalTime.of(21, 0)));
    }

    @Test
    @DisplayName("兼容跨零点：22:00–02:00 在 23:00 与 01:00 均为 OPEN，中午为 CLOSED")
    void overnightCompatible() {
        assertEquals(StoreHoursRules.OPEN,
                StoreHoursRules.openStatus(LocalTime.of(22, 0), LocalTime.of(2, 0), LocalTime.of(23, 0)));
        assertEquals(StoreHoursRules.OPEN,
                StoreHoursRules.openStatus(LocalTime.of(22, 0), LocalTime.of(2, 0), LocalTime.of(1, 0)));
        assertEquals(StoreHoursRules.CLOSED,
                StoreHoursRules.openStatus(LocalTime.of(22, 0), LocalTime.of(2, 0), LocalTime.of(12, 0)));
    }
}
