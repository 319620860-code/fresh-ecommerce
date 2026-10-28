package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.algorithm.DemandFactors;
import com.fresh.algorithm.ForecastBacktest;
import com.fresh.algorithm.ForecastModels;
import com.fresh.algorithm.HttpWeatherFactor;
import com.fresh.algorithm.WeatherFactor;
import com.fresh.common.BizException;
import com.fresh.dto.SalesForecastVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.SalesForecastService;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 销量预测实现：移动平均 / Holt 线性趋势 / Holt-Winters(周期 7) 三模型择优，
 * 用最后 H 天做验证集，按 MAPE 最小选模型，再在全量历史上重训并预测未来 H 天。
 */
@Service
public class SalesForecastServiceImpl implements SalesForecastService {

    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private SalesDailyMapper salesDailyMapper;
    @Autowired
    private ProductMapper productMapper;

    /** 天气外生因子开关：默认关闭（毕设环境无气象 API）。开启后按 forecast.weather.factors 配置表生效。 */
    @Value("${forecast.weather.enabled:false}")
    private boolean weatherEnabled;

    /** 天气因子配置表（yyyy-MM-dd:系数 逗号分隔），provider=config 时解析生效。 */
    @Value("${forecast.weather.factors:}")
    private String weatherFactorsRaw;

    /** 天气因子提供方：config=配置表 / http=真实气象 API（wttr.in，免 Key）。 */
    @Value("${forecast.weather.provider:config}")
    private String weatherProvider;

    /** 天气因子城市（provider=http 时生效）。 */
    @Value("${forecast.weather.city:Chengdu}")
    private String weatherCity;

    /** 天气因子提供方实例：默认 Noop（恒 1.0），启动时按 provider 异步切换。 */
    private volatile WeatherFactor weatherFactor = new DemandFactors.NoopWeatherFactor();

    private static final Logger log = LoggerFactory.getLogger(SalesForecastServiceImpl.class);

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("MM-dd");

    /**
     * 天气因子启动时异步初始化。
     *
     * <p>历史问题：原先在 forecast() 内懒初始化，provider=http 时第一次预测请求要同步等
     * wttr.in 响应（超时上限约 14s），首请求长时间挂起。改为守护线程后台初始化，
     * 就绪前预测自动降级为「仅节假日因子」，不阻塞任何请求。</p>
     */
    @PostConstruct
    public void initWeatherFactorAsync() {
        if (!weatherEnabled) {
            return;
        }
        Thread worker = new Thread(() -> {
            try {
                if ("http".equalsIgnoreCase(weatherProvider)) {
                    weatherFactor = new HttpWeatherFactor(weatherCity);
                } else {
                    weatherFactor = new DemandFactors.ConfigurableWeatherFactor(weatherFactorsRaw);
                }
                log.info("天气因子初始化完成: provider={}, available={}", weatherProvider, weatherFactor.available());
            } catch (Exception e) {
                log.warn("天气因子初始化失败（不影响预测，降级为仅节假日因子）: {}", e.getMessage());
            }
        }, "weather-factor-init");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public SalesForecastVO forecast(Long userId, int horizon, int historyDays) {
        // 天气因子已改为启动时异步初始化（initWeatherFactorAsync），此处不再同步阻塞等待。
        // 初始化未就绪时 weatherFactor 仍为 Noop（恒 1.0），预测自动降级为仅节假日因子。
        Long merchantId = resolveMerchantId(userId);
        int H = Math.min(Math.max(horizon, 1), 30);
        int HD = Math.min(Math.max(historyDays, 14), 120);

        LocalDate today = LocalDate.now();
        // 历史窗口取「最近 HD 个完整日」= [today-HD, today-1]，排除当天（数据不完整，避免尾随 0 带崩预测）
        LocalDate end = today.minusDays(1);
        LocalDate from = end.minusDays(HD - 1L);

        List<SalesDaily> rows = salesDailyMapper.selectList(new LambdaQueryWrapper<SalesDaily>()
                .eq(SalesDaily::getMerchantId, merchantId)
                .ge(SalesDaily::getStatDate, from)
                .le(SalesDaily::getStatDate, end));

        // 门店级日销量序列（缺失日期补 0）
        Map<LocalDate, Integer> dailyMap = new TreeMap<>();
        for (SalesDaily r : rows) {
            dailyMap.merge(r.getStatDate(), r.getQuantity() == null ? 0 : r.getQuantity(), Integer::sum);
        }
        double[] series = new double[HD];
        List<String> historyDates = new ArrayList<>(HD);
        List<Integer> historyValues = new ArrayList<>(HD);
        for (int i = 0; i < HD; i++) {
            LocalDate d = from.plusDays(i);
            int v = dailyMap.getOrDefault(d, 0);
            series[i] = v;
            historyDates.add(d.format(FMT));
            historyValues.add(v);
        }

        // ---------- 模型择优（最后 H 天为验证集） ----------
        ForecastModels.ForecastModel[] models = { new ForecastModels.MovingAverage(),
                new ForecastModels.HoltLinear(), new ForecastModels.HoltWinters() };
        List<SalesForecastVO.ModelScore> candidates = new ArrayList<>();
        SalesForecastVO.Metrics metrics = new SalesForecastVO.Metrics();
        ForecastModels.ForecastModel bestModel = models[0];

        boolean canValidate = HD >= H + 14;
        if (canValidate) {
            double[] train = Arrays.copyOfRange(series, 0, HD - H);
            double[] valid = Arrays.copyOfRange(series, HD - H, HD);
            double bestMape = Double.MAX_VALUE;
            double bestMae = 0, bestRmse = 0;
            for (ForecastModels.ForecastModel m : models) {
                double[] pred = m.forecast(train, H);
                double[] sc = score(valid, pred);
                candidates.add(scoreOf(m.name(), sc));
                if (sc[1] < bestMape) {
                    bestMape = sc[1];
                    bestMae = sc[0];
                    bestRmse = sc[2];
                    bestModel = m;
                }
            }
            // 残差标准差（用于置信区间）
            double[] bestPred = bestModel.forecast(train, H);
            double residualStd = residualStd(valid, bestPred);
            metrics.setModel(bestModel.name());
            metrics.setMae(round(bestMae));
            metrics.setMape(round(bestMape));
            metrics.setRmse(round(bestRmse));
            return buildVo(H, historyDates, historyValues, bestModel.forecast(series, H), residualStd,
                    metrics, candidates, backtest(series, historyDates, bestModel, H, metrics.getMape()),
                    replenishment(merchantId, rows, from, today, H));
        }

        // 历史不足：退化为移动平均，指标用样本内残差近似
        double[] pred = bestModel.forecast(series, H);
        double[] inScore = score(series, bestModel.forecast(series, series.length));
        candidates.add(scoreOf(bestModel.name(), inScore));
        metricFill(metrics, bestModel.name(), inScore);
        return buildVo(H, historyDates, historyValues, pred, residualStd(series, bestModel.forecast(series, series.length)),
                metrics, candidates, null, replenishment(merchantId, rows, from, today, H));
    }

    /**
     * 滚动原点回测：对采用模型做逐日回测，窗口取最近最多 30 个完整日。
     *
     * <p>回测窗口不早于 2 个季节周期（14 天）起算——更早的目标日只有几天可训练，
     * 误差主要来自样本不足而非模型本身，画进曲线只会误导。</p>
     */
    private SalesForecastVO.Backtest backtest(double[] series, List<String> historyDates,
                                              ForecastModels.ForecastModel model, int H, double holdoutMape) {
        int firstTarget = Math.max(2 * ForecastModels.PERIOD, series.length - 30);
        ForecastBacktest.Result r = ForecastBacktest.run(series, model, H, firstTarget);
        if (r == null || r.getSamples() == 0) {
            return null;
        }
        SalesForecastVO.Backtest bt = new SalesForecastVO.Backtest();
        bt.setModel(model.name());
        List<String> dates = new ArrayList<>(r.getDays());
        List<Double> mape = new ArrayList<>(r.getDays());
        List<Double> ma = new ArrayList<>(r.getDays());
        for (int i = 0; i < r.getDays(); i++) {
            dates.add(historyDates.get(r.getStartIndex() + i));
            mape.add(Double.isNaN(r.getMape()[i]) ? null : round(r.getMape()[i]));
            ma.add(Double.isNaN(r.getMapeMa()[i]) ? null : round(r.getMapeMa()[i]));
        }
        bt.setDates(dates);
        bt.setMape(mape);
        bt.setMapeMovingAverage(ma);
        bt.setAvgMape(round(r.getAvgMape()));
        bt.setHoldoutMape(holdoutMape);
        bt.setDays(r.getDays());
        bt.setOrigins(r.getOrigins());
        bt.setSamples(r.getSamples());
        return bt;
    }

    // ==================== 组装 VO ====================

    private SalesForecastVO buildVo(int H, List<String> hDates, List<Integer> hValues, double[] forecast,
                                    double std, SalesForecastVO.Metrics metrics,
                                    List<SalesForecastVO.ModelScore> candidates,
                                    SalesForecastVO.Backtest backtest,
                                    List<SalesForecastVO.ReplenishItem> replenish) {
        SalesForecastVO vo = new SalesForecastVO();
        vo.setHorizonDays(H);
        vo.setHistoryDates(hDates);
        vo.setHistoryValues(hValues);
        vo.setBacktest(backtest);

        double avg = hValues.stream().mapToInt(Integer::intValue).average().orElse(0);
        metrics.setAvgDaily(round(avg));
        metrics.setHistoryDays(hValues.size());
        metrics.setCandidates(candidates);
        vo.setMetrics(metrics);

        LocalDate base = LocalDate.now();
        List<String> fDates = new ArrayList<>(H);
        List<Double> fValues = new ArrayList<>(H);
        List<Double> lower = new ArrayList<>(H);
        List<Double> upper = new ArrayList<>(H);
        // 外生因子（论文 4.1：节假日/节令 + 可选天气）逐日乘性系数
        List<Double> adjustFactors = new ArrayList<>(H);
        List<String> adjustNotes = new ArrayList<>(H);
        double z = 1.96;
        for (int i = 0; i < H; i++) {
            LocalDate d = base.plusDays(i);
            double holiday = DemandFactors.holidayFactor(d);
            double weather = weatherFactor.factor(d);
            double factor = holiday * weather;
            adjustFactors.add(round(factor));
            String note = DemandFactors.holidayNote(d);
            String wdesc = weatherFactor.describe(d);
            if (weather != 1.0 || (wdesc != null && !wdesc.isEmpty())) {
                String wpart = (wdesc == null || wdesc.isEmpty())
                        ? "天气" + round(weather)
                        : wdesc + (weather != 1.0 ? "×" + round(weather) : "");
                note = (note.isEmpty() ? "" : note + "+") + wpart;
            }
            adjustNotes.add(note);

            fDates.add(d.format(FMT));
            double v = round(Math.max(0, forecast[i] * factor));
            double half = round(z * std);
            fValues.add(v);
            lower.add(Math.max(0, round(v - half)));
            upper.add(round(v + half));
        }
        vo.setForecastDates(fDates);
        vo.setForecastValues(fValues);
        vo.setLowerBounds(lower);
        vo.setUpperBounds(upper);
        vo.setAdjustFactors(adjustFactors);
        vo.setAdjustNotes(adjustNotes);
        vo.setWeatherEnabled(weatherEnabled);
        vo.setReplenishment(replenish);
        return vo;
    }

    // ==================== 补货建议 ====================

    private List<SalesForecastVO.ReplenishItem> replenishment(Long merchantId, List<SalesDaily> rows,
                                                              LocalDate from, LocalDate today, int H) {
        // 近 14 天各商品日均
        LocalDate recentFrom = today.minusDays(13);
        Map<Long, long[]> perProduct = new TreeMap<>();
        for (SalesDaily r : rows) {
            if (r.getStatDate().isBefore(recentFrom)) {
                continue;
            }
            perProduct.computeIfAbsent(r.getProductId(), k -> new long[]{0, 0});
            perProduct.get(r.getProductId())[0] += (r.getQuantity() == null ? 0 : r.getQuantity());
            perProduct.get(r.getProductId())[1]++;
        }

        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .eq(Product::getStatus, 1));

        List<SalesForecastVO.ReplenishItem> list = new ArrayList<>();
        for (Product p : products) {
            long sold = 0;
            if (perProduct.containsKey(p.getId())) {
                sold = perProduct.get(p.getId())[0];
            }
            double avgDaily = sold / 14.0;
            double forecastTotal = avgDaily * H;
            double target = forecastTotal * 1.2;  // 含 20% 安全库存
            int stock = p.getStock() == null ? 0 : p.getStock();
            int suggest = (int) Math.max(0, Math.ceil(target - stock));
            int threshold = p.getAlertThreshold() == null ? 0 : p.getAlertThreshold();
            double daysToStockout = avgDaily > 0 ? stock / avgDaily : 999;

            String urgency;
            if (suggest <= 0) {
                urgency = "LOW";
            } else if (stock <= threshold || daysToStockout < H) {
                urgency = "HIGH";
            } else if (daysToStockout < 2 * H) {
                urgency = "MEDIUM";
            } else {
                urgency = "LOW";
            }
            if (suggest <= 0 && urgency.equals("LOW")) {
                continue; // 无需补货的不列出
            }

            SalesForecastVO.ReplenishItem it = new SalesForecastVO.ReplenishItem();
            it.setProductId(p.getId());
            it.setProductName(p.getName());
            it.setProductImage(p.getMainImage());
            it.setStock(stock);
            it.setAlertThreshold(threshold);
            it.setAvgDaily(round(avgDaily));
            it.setForecastTotal(round(forecastTotal));
            it.setSuggestReplenish(suggest);
            it.setDaysToStockout(round(daysToStockout));
            it.setUrgency(urgency);
            list.add(it);
        }
        list.sort(Comparator
                .comparingInt((SalesForecastVO.ReplenishItem i) -> urgencyRank(i.getUrgency()))
                .thenComparingDouble(SalesForecastVO.ReplenishItem::getDaysToStockout));
        return list.size() > 12 ? list.subList(0, 12) : list;
    }

    private int urgencyRank(String u) {
        switch (u) {
            case "HIGH": return 0;
            case "MEDIUM": return 1;
            default: return 2;
        }
    }

    // ==================== 指标计算 ====================

    /** 返回 [mae, mape, rmse]；MAPE 跳过实际值为 0 的样本（否则会爆炸） */
    private double[] score(double[] actual, double[] pred) {
        int n = Math.min(actual.length, pred.length);
        double sae = 0, sse = 0, sape = 0;
        int pctN = 0;
        for (int i = 0; i < n; i++) {
            double e = Math.abs(actual[i] - pred[i]);
            sae += e;
            sse += e * e;
            if (actual[i] > 0) {
                sape += e / actual[i];
                pctN++;
            }
        }
        double mae = n > 0 ? sae / n : 0;
        double rmse = n > 0 ? Math.sqrt(sse / n) : 0;
        double mape = pctN > 0 ? sape / pctN * 100 : 0;
        return new double[]{mae, mape, rmse};
    }

    private double residualStd(double[] actual, double[] pred) {
        int n = Math.min(actual.length, pred.length);
        if (n == 0) {
            return 0;
        }
        double mean = 0;
        for (int i = 0; i < n; i++) {
            mean += actual[i] - pred[i];
        }
        mean /= n;
        double var = 0;
        for (int i = 0; i < n; i++) {
            double d = (actual[i] - pred[i]) - mean;
            var += d * d;
        }
        return Math.sqrt(var / n);
    }

    private SalesForecastVO.ModelScore scoreOf(String name, double[] sc) {
        SalesForecastVO.ModelScore ms = new SalesForecastVO.ModelScore();
        ms.setModel(name);
        ms.setMae(round(sc[0]));
        ms.setMape(round(sc[1]));
        ms.setRmse(round(sc[2]));
        return ms;
    }

    private void metricFill(SalesForecastVO.Metrics m, String name, double[] sc) {
        m.setModel(name);
        m.setMae(round(sc[0]));
        m.setMape(round(sc[1]));
        m.setRmse(round(sc[2]));
    }

    private double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m.getId();
    }

    // 预测模型实现见 com.fresh.algorithm.ForecastModels（抽成独立纯函数类，便于单元测试）
}
