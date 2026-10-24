package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 销量预测模型单元测试。
 *
 * <p>模型已抽取为纯函数（{@link ForecastModels}），因此测试不需要数据库、
 * 不需要启动 Spring 容器，秒级完成，适合放入 CI。</p>
 */
class ForecastModelsTest {

    @Test
    @DisplayName("移动平均：常数序列的预测值应等于该常数")
    void movingAverageKeepsConstant() {
        double[] y = new double[20];
        Arrays.fill(y, 10.0);
        double[] out = new ForecastModels.MovingAverage().forecast(y, 7);
        assertEquals(7, out.length);
        for (double v : out) {
            assertEquals(10.0, v, 1e-6);
        }
    }

    @Test
    @DisplayName("移动平均：预测长度等于 horizon 且不会出现负数")
    void movingAverageLengthAndNonNegative() {
        double[] y = {5, 8, 3, 0, 12, 7, 4};
        double[] out = new ForecastModels.MovingAverage().forecast(y, 5);
        assertEquals(5, out.length);
        for (double v : out) {
            assertTrue(v >= 0, "预测值不应为负");
        }
    }

    @Test
    @DisplayName("Holt 线性：上升趋势序列的预测应继续走高")
    void holtFollowsUpwardTrend() {
        double[] y = new double[30];
        for (int i = 0; i < y.length; i++) {
            y[i] = 10 + i;
        }
        double[] out = new ForecastModels.HoltLinear().forecast(y, 3);
        assertEquals(3, out.length);
        assertTrue(out[0] > y[y.length - 1], "预测首值应高于最后一个历史值");
        assertTrue(out[2] > out[0], "趋势应继续上升");
    }

    @Test
    @DisplayName("Holt-Winters：能复现 7 天周期（周末高点被还原）")
    void holtWintersReproducesWeeklySeasonality() {
        double[] y = new double[56];
        for (int i = 0; i < y.length; i++) {
            int d = i % 7;
            y[i] = (d == 5 || d == 6) ? 200 : 100; // 周末走高
        }
        double[] out = new ForecastModels.HoltWinters().forecast(y, 7);
        assertEquals(7, out.length);
        assertTrue(out[5] > out[0], "预测窗口内的周期高点应被复现");
        assertTrue(out[6] > out[0], "预测窗口内的周期高点应被复现");
    }

    @Test
    @DisplayName("Holt-Winters：历史不足 2 个周期时退化为 Holt 线性且不抛异常")
    void holtWintersFallsBackWhenDataTooShort() {
        double[] y = {3, 5, 4, 6, 8};
        double[] out = new ForecastModels.HoltWinters().forecast(y, 3);
        assertEquals(3, out.length);
        for (double v : out) {
            assertTrue(v >= 0);
        }
    }

    @Test
    @DisplayName("三个模型的展示名应互不相同（前端候选模型表依赖）")
    void modelNamesAreDistinct() {
        String a = new ForecastModels.MovingAverage().name();
        String b = new ForecastModels.HoltLinear().name();
        String c = new ForecastModels.HoltWinters().name();
        assertNotEquals(a, b);
        assertNotEquals(b, c);
        assertNotEquals(a, c);
    }
}
