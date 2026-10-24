package com.fresh.algorithm;

import java.util.Arrays;

/**
 * 销量预测模型集合。
 *
 * <p>三个候选模型实现同一 {@link ForecastModel} 抽象，全部为**纯函数、无外部依赖**，
 * 便于单元测试（见 {@code ForecastModelsTest}）。服务层用最后若干天作验证集、
 * 以 MAPE 最小择优后，再用全量历史重新预测。</p>
 */
public final class ForecastModels {

    /** 季节周期：7 天（体现生鲜「周末走高」的消费规律） */
    public static final int PERIOD = 7;

    private ForecastModels() {
    }

    /** 预测模型：输入历史序列 y，输出未来 h 天的预测值 */
    public interface ForecastModel {
        String name();

        double[] forecast(double[] y, int h);
    }

    /** 移动平均（MA7）：用最近 k 天均值做平预测，作为基线模型 */
    public static class MovingAverage implements ForecastModel {
        @Override
        public String name() {
            return "移动平均(MA7)";
        }

        @Override
        public double[] forecast(double[] y, int h) {
            int k = Math.min(7, Math.max(1, y.length));
            double s = 0;
            for (int i = y.length - k; i < y.length; i++) {
                s += y[i];
            }
            double avg = s / k;
            double[] out = new double[h];
            Arrays.fill(out, Math.max(0, avg));
            return out;
        }
    }

    /** Holt 线性趋势指数平滑：能跟随上升/下降趋势 */
    public static class HoltLinear implements ForecastModel {
        @Override
        public String name() {
            return "Holt线性趋势";
        }

        @Override
        public double[] forecast(double[] y, int h) {
            double alpha = 0.5, beta = 0.3;
            double level = y[0];
            double trend = y.length > 1 ? y[1] - y[0] : 0;
            for (int t = 1; t < y.length; t++) {
                double prev = level;
                level = alpha * y[t] + (1 - alpha) * (level + trend);
                trend = beta * (level - prev) + (1 - beta) * trend;
            }
            double[] out = new double[h];
            for (int i = 0; i < h; i++) {
                out[i] = Math.max(0, level + (i + 1) * trend);
            }
            return out;
        }
    }

    /** Holt-Winters 加性季节模型（周期 7）：同时刻画趋势与周内周期性 */
    public static class HoltWinters implements ForecastModel {
        @Override
        public String name() {
            return "Holt-Winters(周期7)";
        }

        @Override
        public double[] forecast(double[] y, int h) {
            int m = PERIOD;
            if (y.length < 2 * m) {
                return new HoltLinear().forecast(y, h);
            }
            double alpha = 0.4, beta = 0.15, gamma = 0.3;
            double sum1 = 0, sum2 = 0;
            for (int i = 0; i < m; i++) {
                sum1 += y[i];
            }
            for (int i = m; i < 2 * m; i++) {
                sum2 += y[i];
            }
            double lvl0 = sum1 / m;
            double trd0 = (sum2 / m - lvl0) / m;
            double[] seas = new double[m];
            for (int i = 0; i < m; i++) {
                seas[i] = y[i] - lvl0;
            }
            double level = lvl0, trend = trd0;
            for (int t = m; t < y.length; t++) {
                int si = t % m;
                double prev = level;
                double s = seas[si];
                level = alpha * (y[t] - s) + (1 - alpha) * (level + trend);
                trend = beta * (level - prev) + (1 - beta) * trend;
                seas[si] = gamma * (y[t] - level) + (1 - gamma) * s;
            }
            double[] out = new double[h];
            for (int i = 0; i < h; i++) {
                int si = (y.length + i) % m;
                out[i] = Math.max(0, level + (i + 1) * trend + seas[si]);
            }
            return out;
        }
    }
}
