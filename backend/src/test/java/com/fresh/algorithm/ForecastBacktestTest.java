package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 滚动原点回测单元测试。
 *
 * <p>{@link ForecastBacktest} 是纯函数（无数据库、无 Spring 容器），因此这里用合成序列
 * 逐条锁死口径：零销量跳过、无未来数据泄漏、窗口与滚动平均行为。</p>
 */
class ForecastBacktestTest {

    private static double[] constant(int n, double v) {
        double[] y = new double[n];
        Arrays.fill(y, v);
        return y;
    }

    /** 固定输出某个值的玩具模型，用于把 MAPE 精确对账 */
    private static ForecastModels.ForecastModel fixed(double v) {
        return new ForecastModels.ForecastModel() {
            @Override
            public String name() {
                return "固定值";
            }

            @Override
            public double[] forecast(double[] y, int h) {
                double[] out = new double[h];
                Arrays.fill(out, v);
                return out;
            }
        };
    }

    @Test
    @DisplayName("常数序列 + 移动平均：每个目标日 MAPE 应为 0")
    void constantSeriesHasZeroError() {
        ForecastBacktest.Result r =
                ForecastBacktest.run(constant(40, 10), new ForecastModels.MovingAverage(), 7, 14);
        assertEquals(26, r.getDays());
        assertEquals(14, r.getStartIndex());
        for (double m : r.getMape()) {
            assertEquals(0.0, m, 1e-9);
        }
        assertEquals(0.0, r.getAvgMape(), 1e-9);
        assertTrue(r.getSamples() > 0);
    }

    @Test
    @DisplayName("系统性低估：逐日 MAPE 与总体 MAPE 精确等于低估比例")
    void biasShowsUpAsExactMape() {
        // 实际恒为 100，模型恒报 90 → 每个样本 APE 都是 10%
        ForecastBacktest.Result r = ForecastBacktest.run(constant(30, 100), fixed(90), 5, 20);
        assertEquals(10, r.getDays());
        assertEquals(5, r.getOrigins());
        assertEquals(50, r.getSamples());
        for (double m : r.getMape()) {
            assertEquals(10.0, m, 1e-9);
        }
        assertEquals(10.0, r.getAvgMape(), 1e-9);
    }

    @Test
    @DisplayName("实际销量为 0 的目标日跳过（MAPE 无定义），不污染总体")
    void zeroActualDaysAreSkipped() {
        double[] y = new double[30];
        Arrays.fill(y, 0, 20, 10.0);   // 前 20 天有量
        // 后 10 天全为 0（缺数据日补 0 的真实形态）
        ForecastBacktest.Result r = ForecastBacktest.run(y, new ForecastModels.MovingAverage(), 7, 14);
        // 目标日 14..19 有量：6 天 × 每天 7 个原点
        assertEquals(42, r.getSamples());
        for (int i = 0; i < 6; i++) {
            assertFalse(Double.isNaN(r.getMape()[i]), "有量的目标日应给出 MAPE");
        }
        for (int i = 6; i < r.getDays(); i++) {
            assertTrue(Double.isNaN(r.getMape()[i]), "零销量目标日必须无定义");
        }
        // 常数列 + MA7 完美预测 → 有量那些天的误差本就是 0
        assertEquals(0.0, r.getAvgMape(), 1e-9);
    }

    @Test
    @DisplayName("无未来数据泄漏：目标日之后的取值变化不得影响该日 MAPE")
    void noLookAhead() {
        double[] a = constant(30, 100);
        double[] b = new double[30];
        Arrays.fill(b, 0, 15, 100.0);  // 与 a 只在第 15 天之后不同
        Arrays.fill(b, 15, 30, 10.0);

        ForecastBacktest.Result ra = ForecastBacktest.run(a, new ForecastModels.MovingAverage(), 7, 14);
        ForecastBacktest.Result rb = ForecastBacktest.run(b, new ForecastModels.MovingAverage(), 7, 14);

        // 目标日 14（下标 0）：两个序列在原点之前完全一致 → MAPE 必须相同
        assertEquals(ra.getMape()[0], rb.getMape()[0], 1e-12);
        // 目标日 15 起才受影响：a 仍是 0，b 因实际跳水到 10 而误差放大
        assertEquals(0.0, ra.getMape()[1], 1e-9);
        assertNotEquals(ra.getMape()[1], rb.getMape()[1], 1e-6);
    }

    @Test
    @DisplayName("窗口起点越界时收敛到最后一个下标，只回测 1 天")
    void clampsFirstTargetIndexToLastDay() {
        ForecastBacktest.Result r = ForecastBacktest.run(constant(30, 5), new ForecastModels.MovingAverage(), 7, 99);
        assertEquals(1, r.getDays());
        assertEquals(29, r.getStartIndex());
        assertEquals(7, r.getOrigins());
    }

    @Test
    @DisplayName("窗口起点过早时抬到最短训练长度")
    void clampsFirstTargetIndexToMinTrain() {
        ForecastBacktest.Result r = ForecastBacktest.run(constant(30, 5), new ForecastModels.MovingAverage(), 7, -10);
        assertEquals(ForecastBacktest.MIN_TRAIN, r.getStartIndex());
        assertEquals(30 - ForecastBacktest.MIN_TRAIN, r.getDays());
    }

    @Test
    @DisplayName("历史过短或序列为空时返回 null，不抛异常")
    void insufficientHistoryReturnsNull() {
        assertNull(ForecastBacktest.run(new double[]{1, 2}, new ForecastModels.MovingAverage(), 7, 14));
        assertNull(ForecastBacktest.run(null, new ForecastModels.MovingAverage(), 7, 14));
        assertNull(ForecastBacktest.run(constant(10, 3), null, 7, 2));
    }

    @Test
    @DisplayName("滚动平均忽略无定义日：窗口全空则输出无定义")
    void movingAverageSkipsNaN() {
        double[] ma = ForecastBacktest.movingAverage(
                new double[]{Double.NaN, 10, 20, Double.NaN});
        assertTrue(Double.isNaN(ma[0]));
        assertEquals(10.0, ma[1], 1e-9);
        assertEquals(15.0, ma[2], 1e-9);
        assertEquals(15.0, ma[3], 1e-9);
    }
}
