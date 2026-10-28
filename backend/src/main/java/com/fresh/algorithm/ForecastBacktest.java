package com.fresh.algorithm;

import java.util.Arrays;

/**
 * 滚动原点回测（rolling-origin backtest）：把历史序列的最后若干天当作回测窗口，
 * 对窗口内每个「目标日」，用该日之前的数据反复训练并预测未来 1..horizon 天，
 * 把所有命中该日的预测（不同原点 × 不同步长）的绝对百分比误差取平均，得到逐日 MAPE 曲线。
 *
 * <p>与「单一原点做一次留出」相比，同一天会被多个原点、多个步长重复预测，
 * 样本更多，也不会被某一天的偶然波动整条带偏；口径也更贴近线上真实用法
 * ——每天只能用当时能看到的数据去预测未来。</p>
 *
 * <p>纯函数、无外部依赖，可单测（见 {@code ForecastBacktestTest}）。</p>
 */
public final class ForecastBacktest {

    /** 训练序列最短长度：再短 Holt 初始斜率与移动平均窗口都无从计算 */
    public static final int MIN_TRAIN = 2;

    /** 逐日 MAPE 的滚动平均窗口（天）：单日误差噪声大，靠这条线看趋势 */
    public static final int MOVING_WINDOW = 7;

    private ForecastBacktest() {
    }

    /** 回测结果（索引与目标日一一对应，日期格式化由调用方负责） */
    public static class Result {
        /** 逐日 MAPE（%）；NaN 表示该目标日实际销量为 0，MAPE 无定义已跳过 */
        private final double[] mape;
        /** mape 的滚动平均（窗口 {@link #MOVING_WINDOW}，忽略 NaN） */
        private final double[] mapeMa;
        /** 回测窗口起点在原始序列中的下标 */
        private final int startIndex;
        /** 参与回测的目标日数 */
        private final int days;
        /** 单个目标日最多被多少个预测原点命中（= 预测步长上限） */
        private final int origins;
        /** 全部「原点 × 步长」样本的 MAPE（%），与留出口径同量纲，可直接比较 */
        private final double avgMape;
        /** 参与统计的样本数（仅实际值 > 0 的样本计入） */
        private final int samples;

        Result(double[] mape, double[] mapeMa, int startIndex, int days, int origins,
               double avgMape, int samples) {
            this.mape = mape;
            this.mapeMa = mapeMa;
            this.startIndex = startIndex;
            this.days = days;
            this.origins = origins;
            this.avgMape = avgMape;
            this.samples = samples;
        }

        public double[] getMape() {
            return mape;
        }

        public double[] getMapeMa() {
            return mapeMa;
        }

        public int getStartIndex() {
            return startIndex;
        }

        public int getDays() {
            return days;
        }

        public int getOrigins() {
            return origins;
        }

        public double getAvgMape() {
            return avgMape;
        }

        public int getSamples() {
            return samples;
        }
    }

    /**
     * @param y               历史序列（下标 0..y.length-1 按日期升序，缺失日已补 0）
     * @param model           被回测的模型
     * @param horizon         单次预测的最大步长（>=1）
     * @param firstTargetIndex 回测窗口起点下标：早于它的日期不参与回测（训练历史太短，误差无参考价值）。
     *                         会被夹到 {@link #MIN_TRAIN} 与最后一个下标之间
     * @return 回测结果；历史不足以形成任何「原点 → 目标日」样本时返回 {@code null}
     */
    public static Result run(double[] y, ForecastModels.ForecastModel model, int horizon, int firstTargetIndex) {
        if (y == null || y.length < MIN_TRAIN + 1 || model == null) {
            return null;
        }
        int h = Math.max(1, horizon);
        int startIndex = Math.min(Math.max(firstTargetIndex, MIN_TRAIN), y.length - 1);
        int days = y.length - startIndex;
        if (days < 1) {
            return null;
        }
        double[] mape = new double[days];
        Arrays.fill(mape, Double.NaN);

        double apeSumAll = 0;
        int samplesAll = 0;
        int maxOrigins = 0;

        for (int t = startIndex; t < y.length; t++) {
            double actual = y[t];
            // 原点 o 的可见历史为 [0, o]，预测 o+1..o+h；命中 t 要求步长 d = t - o ∈ [1, h]
            int from = Math.max(MIN_TRAIN - 1, t - h);
            int originCount = t - from;
            maxOrigins = Math.max(maxOrigins, originCount);
            if (actual <= 0) {
                continue; // 实际为 0 时 MAPE 无定义，跳过（与单点留出口径一致）
            }
            double apeSum = 0;
            for (int o = from; o <= t - 1; o++) {
                int step = t - o;
                double pred = model.forecast(Arrays.copyOfRange(y, 0, o + 1), step)[step - 1];
                double ape = Math.abs(actual - pred) / actual * 100.0;
                apeSum += ape;
                apeSumAll += ape;
                samplesAll++;
            }
            mape[t - startIndex] = apeSum / originCount;
        }

        return new Result(mape, movingAverage(mape), startIndex, days, maxOrigins,
                samplesAll > 0 ? apeSumAll / samplesAll : 0, samplesAll);
    }

    /** 尾部滚动平均：窗口内全为 NaN 时输出 NaN，避免把「无定义」画成 0 误差 */
    static double[] movingAverage(double[] values) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            double sum = 0;
            int count = 0;
            for (int j = Math.max(0, i - MOVING_WINDOW + 1); j <= i; j++) {
                if (!Double.isNaN(values[j])) {
                    sum += values[j];
                    count++;
                }
            }
            out[i] = count > 0 ? sum / count : Double.NaN;
        }
        return out;
    }
}
