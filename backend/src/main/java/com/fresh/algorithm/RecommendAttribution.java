package com.fresh.algorithm;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 推荐成交归因（纯函数）：推荐位曝光/点击计数 + 「点击后 N 天内支付且订单含该商品」的成交归因。
 *
 * <p>与 Node 演示端 {@code /api/admin/stats/recommend-funnel} 同口径，保证两套后端的看板可比；
 * 差异只有一处：本实现取「整单内最晚一次推荐点击」归因，不依赖订单明细的数据库返回顺序，
 * 因此同一份数据重复计算结果恒定。
 */
public final class RecommendAttribution {

    /** 推荐位来源：rec:home / rec:detail / rec:cart / rec:repurchase 及其历史别名 */
    private static final Pattern REC_SOURCE =
            Pattern.compile("^rec:|:rec|recommend|cross|repurchase", Pattern.CASE_INSENSITIVE);

    private RecommendAttribution() {
    }

    /** 一条埋点（只带归因需要的四个字段） */
    public record Event(Long userId, Long productId, String type, String source, LocalDateTime at) {
    }

    /** 一笔已支付订单（明细只带商品 id，用于命中判定） */
    public record PaidOrder(Long orderId, Long userId, BigDecimal payAmount,
                            LocalDateTime payTime, List<Long> productIds) {
    }

    /** 单个推荐位的归因结果 */
    public record Row(String source, long exposures, long clicks, long orders,
                      BigDecimal gmv, double ctr) {
    }

    /** 汇总结果 */
    public record Result(long exposures, long clicks, double ctr,
                         long convertedOrders, double conversionRate,
                         BigDecimal recommendGmv, BigDecimal totalGmv, double gmvShare,
                         List<Row> rows) {
    }

    private static final class Bucket {
        long exposures;
        long clicks;
        long orders;
        BigDecimal gmv = BigDecimal.ZERO;
    }

    /**
     * @param events            窗口内全部埋点（含非推荐位，内部自行过滤）
     * @param orders            窗口内已支付订单
     * @param attributionWindow 点击→成交的归因时间窗，通常 7 天
     */
    public static Result summarize(List<Event> events, List<PaidOrder> orders, Duration attributionWindow) {
        Map<String, Bucket> bySource = new LinkedHashMap<>();
        List<Event> clickRows = new ArrayList<>();
        long exposures = 0;
        long clicks = 0;

        for (Event e : events) {
            if (!isRecommendEvent(e)) {
                continue;
            }
            Bucket b = bucket(bySource, e.source());
            if ("EXPOSE".equals(e.type())) {
                exposures++;
                b.exposures++;
            } else if ("CLICK".equals(e.type())) {
                clicks++;
                b.clicks++;
                if (e.at() != null && e.userId() != null && e.productId() != null) {
                    clickRows.add(e);
                }
            }
        }
        // 归因候选按时间升序，时间相同再按商品与来源定序，消除数据库返回顺序带来的不确定性
        clickRows.sort(Comparator.comparing(Event::at)
                .thenComparing(Event::productId)
                .thenComparing(Event::source));

        BigDecimal totalGmv = BigDecimal.ZERO;
        BigDecimal recommendGmv = BigDecimal.ZERO;
        long convertedOrders = 0;

        for (PaidOrder o : orders) {
            if (o.payAmount() == null || o.payTime() == null) {
                continue;
            }
            totalGmv = totalGmv.add(o.payAmount());
            Event hit = lastClickBefore(o, clickRows, attributionWindow);
            if (hit == null) {
                continue;
            }
            convertedOrders++;
            recommendGmv = recommendGmv.add(o.payAmount());
            Bucket b = bucket(bySource, hit.source());
            b.orders++;
            b.gmv = b.gmv.add(o.payAmount());
        }

        List<Row> rows = new ArrayList<>();
        for (Map.Entry<String, Bucket> en : bySource.entrySet()) {
            Bucket b = en.getValue();
            rows.add(new Row(en.getKey(), b.exposures, b.clicks, b.orders, b.gmv, pct(b.clicks, b.exposures)));
        }
        rows.sort(Comparator.comparing(Row::gmv).thenComparingLong(Row::clicks).reversed());

        return new Result(exposures, clicks, pct(clicks, exposures),
                convertedOrders, pct(convertedOrders, clicks),
                recommendGmv, totalGmv, pct(recommendGmv.doubleValue(), totalGmv.doubleValue()), rows);
    }

    private static boolean isRecommendEvent(Event e) {
        return e.source() != null && e.type() != null && REC_SOURCE.matcher(e.source()).find();
    }

    /** 该订单窗口内最后一次推荐点击；命中即整单归因到那一处推荐位 */
    private static Event lastClickBefore(PaidOrder o, List<Event> clickRows, Duration attributionWindow) {
        if (o.userId() == null || o.productIds() == null || o.productIds().isEmpty()) {
            return null;
        }
        Event best = null;
        for (Event c : clickRows) {
            if (!o.userId().equals(c.userId()) || !o.productIds().contains(c.productId())) {
                continue;
            }
            if (c.at().isAfter(o.payTime())) {
                continue;
            }
            if (Duration.between(c.at(), o.payTime()).compareTo(attributionWindow) > 0) {
                continue;
            }
            if (best == null || c.at().isAfter(best.at())) {
                best = c;
            }
        }
        return best;
    }

    private static Bucket bucket(Map<String, Bucket> bySource, String source) {
        return bySource.computeIfAbsent(source, k -> new Bucket());
    }

    /** 百分比，保留两位；分母为 0 返回 0（看板显示 0% 而非 NaN） */
    public static double pct(double numerator, double denominator) {
        if (denominator <= 0) {
            return 0d;
        }
        return Math.round(numerator * 100.0 / denominator * 100.0) / 100.0;
    }
}
