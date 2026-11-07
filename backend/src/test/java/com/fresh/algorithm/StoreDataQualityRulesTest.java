package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 门店主数据质量规则单元测试：正例 + 负对照，无需数据库与 Spring 容器。
 */
class StoreDataQualityRulesTest {

    private static final BigDecimal RADIUS_3 = new BigDecimal("3");

    @Test
    @DisplayName("正例：成都 lat=104.06 lng=30.57 判定为互换并自动对调")
    void swappedChengduIsCorrected() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                new BigDecimal("104.06"), new BigDecimal("30.57"), 0, null, null, null);
        assertEquals("SWAPPED", o.coordStatus());
        assertTrue(o.coordCorrected());
        assertEquals(0, new BigDecimal("30.57").compareTo(o.latitude()));
        assertEquals(0, new BigDecimal("104.06").compareTo(o.longitude()));
        assertEquals(StoreDataQualityRules.COORD_SWAPPED, o.issues().get(0).code());
        assertFalse(o.hasBlocking(), "互换是警告项，不应阻断审核");
    }

    @Test
    @DisplayName("负对照：正确坐标 lat=30.57 lng=104.06 不得误判为互换")
    void correctChengduIsNotSwapped() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                new BigDecimal("30.57"), new BigDecimal("104.06"), 0, null, null, null);
        assertEquals("OK", o.coordStatus());
        assertFalse(o.coordCorrected());
        assertTrue(o.issues().isEmpty());
    }

    @Test
    @DisplayName("负对照：原值越界且对调后仍越界 → OUT_OF_RANGE（不自动纠正）")
    void outOfRangeStaysBlocked() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                new BigDecimal("104.06"), new BigDecimal("150"), 0, null, null, null);
        assertEquals("OUT_OF_RANGE", o.coordStatus());
        assertFalse(o.coordCorrected());
        assertTrue(o.hasBlocking());
        assertEquals(StoreDataQualityRules.COORD_OUT_OF_RANGE, o.issues().get(0).code());
    }

    @Test
    @DisplayName("坐标缺失 → MISSING / COORD_MISSING")
    void missingCoordinate() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                null, new BigDecimal("104.06"), 0, null, null, null);
        assertEquals("MISSING", o.coordStatus());
        assertTrue(o.hasBlocking());
        assertEquals(StoreDataQualityRules.COORD_MISSING, o.issues().get(0).code());
    }

    @Test
    @DisplayName("开启半小时达但时段/半径为空 → HOURS_EMPTY + RADIUS_MISSING")
    void halfHourWithoutHoursAndRadius() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                new BigDecimal("30.57"), new BigDecimal("104.06"), 1, null, null, null);
        assertEquals("OK", o.coordStatus());
        assertTrue(o.hasBlocking());
        assertTrue(o.issues().stream().anyMatch(i -> StoreDataQualityRules.HOURS_EMPTY.equals(i.code())));
        assertTrue(o.issues().stream().anyMatch(i -> StoreDataQualityRules.RADIUS_MISSING.equals(i.code())));
    }

    @Test
    @DisplayName("负对照：未开启半小时达时时段为空不产生规则")
    void hoursEmptyOnlyForHalfHour() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                new BigDecimal("30.57"), new BigDecimal("104.06"), 0, null, null, null);
        assertFalse(o.issues().stream().anyMatch(i -> StoreDataQualityRules.HOURS_EMPTY.equals(i.code())));
    }

    @Test
    @DisplayName("完整合规档案：无任何问题")
    void cleanStoreHasNoIssue() {
        StoreDataQualityRules.Outcome o = StoreDataQualityRules.evaluate(
                new BigDecimal("30.57"), new BigDecimal("104.06"), 1,
                LocalTime.of(8, 0), LocalTime.of(22, 0), RADIUS_3);
        assertEquals("OK", o.coordStatus());
        assertTrue(o.issues().isEmpty());
        assertFalse(o.hasBlocking());
    }
}
