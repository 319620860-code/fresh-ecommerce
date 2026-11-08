package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.dto.SeckillReconcileRowVO;
import com.fresh.dto.SeckillReconcileRunVO;
import com.fresh.entity.DataQualityEvent;
import com.fresh.entity.Order;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SeckillOrder;
import com.fresh.entity.StockLog;
import com.fresh.mapper.DataQualityEventMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SeckillOrderMapper;
import com.fresh.mapper.StockLogMapper;
import com.fresh.service.DataQualityEventService;
import com.fresh.service.SeckillReconcileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 秒杀库存对账实现（P2）：额度账与流水账各自独立计算，差异按阈值分级落事件中心。
 *
 * <p>只读 {@code seckill_activity / seckill_order / order / stock_log}，不参与秒杀抢购主流程；
 * 唯一写操作是首次对账时回填 {@code seckill_activity.initial_stock} 基线。</p>
 */
@Service
public class SeckillReconcileServiceImpl implements SeckillReconcileService {

    private static final Logger log = LoggerFactory.getLogger(SeckillReconcileServiceImpl.class);

    /** 复用数据质量事件中心的现成规则码 */
    private static final String RULE_CODE = "SECKILL_STOCK_DIFF";

    private static final String DOMAIN = "STOCK";

    /**
     * 对账事件的业务键前缀。刻意不与 D2 采集任务的 {@code seckill:{id}} 混用：
     * 唯一键是 (rule_code, biz_key, event_day)，同一 biz_key 会被 03:40 的采集任务覆盖详情，
     * 对账日报的四个数字就丢了。
     */
    private static final String BIZ_PREFIX = "seckill-reconcile:";

    /** 计入净出库的流水类型：预占出库 - 取消回补 - 部分退款回补 */
    private static final List<String> LEDGER_BIZ_TYPES =
            List.of("ORDER_RESERVE", "ORDER_CANCEL", "REFUND_PARTIAL");

    /** 计入对账的活动回溯窗口（天）：只对近期活动每日出日报，已结束很久的不再重复告警 */
    @Value("${seckill.reconcile.lookback-days:7}")
    private int lookbackDays;

    /** 差异达到该绝对值即 WARN（默认 1：只要不为 0 就要看见） */
    @Value("${seckill.reconcile.warn-threshold:1}")
    private int warnThreshold;

    /** 差异达到该绝对值即 BLOCK（默认 5） */
    @Value("${seckill.reconcile.block-threshold:5}")
    private int blockThreshold;

    @Autowired
    private SeckillActivityMapper seckillActivityMapper;

    @Autowired
    private SeckillOrderMapper seckillOrderMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private StockLogMapper stockLogMapper;

    @Autowired
    private DataQualityEventMapper dataQualityEventMapper;

    @Autowired
    private DataQualityEventService dataQualityEventService;

    @Override
    public List<SeckillReconcileRowVO> preview() {
        return compute();
    }

    @Override
    public SeckillReconcileRunVO run() {
        List<SeckillReconcileRowVO> rows = compute();
        SeckillReconcileRunVO result = new SeckillReconcileRunVO();
        result.setScanned(rows.size());
        result.setRanAt(ScheduleZone.now());
        int created = 0;
        for (SeckillReconcileRowVO row : rows) {
            switch (row.getGrade()) {
                case "WARN" -> result.setWarn(result.getWarn() + 1);
                case "BLOCK" -> result.setBlock(result.getBlock() + 1);
                default -> result.setOk(result.getOk() + 1);
            }
            try {
                boolean inserted = dataQualityEventService.record(DOMAIN, RULE_CODE, row.getSeverity(),
                        BIZ_PREFIX + row.getActivityId(), row.getDetail());
                if (inserted) {
                    created++;
                }
            } catch (Exception e) {
                // 单个活动写事件失败不影响其他活动出日报
                log.warn("秒杀对账事件写入失败 activityId={}: {}", row.getActivityId(), e.getMessage());
            }
        }
        result.setCreated(created);
        result.setRows(rows);
        log.info("秒杀库存对账完成：扫描 {} 个活动，OK {} / WARN {} / BLOCK {}，新增事件 {} 条",
                result.getScanned(), result.getOk(), result.getWarn(), result.getBlock(), created);
        return result;
    }

    @Override
    public List<SeckillReconcileRowVO> history(int days, Long activityId) {
        int window = Math.min(Math.max(days, 1), 90);
        LambdaQueryWrapper<DataQualityEvent> wrapper = new LambdaQueryWrapper<DataQualityEvent>()
                .eq(DataQualityEvent::getRuleCode, RULE_CODE)
                .likeRight(DataQualityEvent::getBizKey, BIZ_PREFIX)
                .ge(DataQualityEvent::getEventDay, ScheduleZone.today().minusDays(window))
                .orderByDesc(DataQualityEvent::getEventDay)
                .orderByDesc(DataQualityEvent::getId);
        if (activityId != null) {
            wrapper.eq(DataQualityEvent::getBizKey, BIZ_PREFIX + activityId);
        }
        return dataQualityEventMapper.selectList(wrapper).stream()
                .map(this::fromEvent)
                .toList();
    }

    // ==================== 计算 ====================

    /**
     * 逐活动计算两本账并分级。
     *
     * <p>基线回填用「条件更新 + 回读」，多实例同时首跑时只有一个能写入，
     * 另一个读到已回填的值，不会出现两份基线。</p>
     */
    private List<SeckillReconcileRowVO> compute() {
        LocalDateTime now = ScheduleZone.now();
        LocalDateTime earliestEnd = now.minusDays(Math.max(lookbackDays, 1));
        List<SeckillActivity> activities = seckillActivityMapper.selectList(
                new LambdaQueryWrapper<SeckillActivity>()
                        .le(SeckillActivity::getStartTime, now)
                        .ge(SeckillActivity::getEndTime, earliestEnd)
                        .orderByAsc(SeckillActivity::getId));
        if (activities.isEmpty()) {
            return List.of();
        }

        Map<Long, SeckillActivity> activityMap = activities.stream()
                .collect(Collectors.toMap(SeckillActivity::getId, Function.identity(), (a, b) -> a));
        List<Long> activityIds = new ArrayList<>(activityMap.keySet());

        // 1) 成功参与记录：seckill_order 一行 = 成交 1 件
        List<SeckillOrder> records = seckillOrderMapper.selectList(
                new LambdaQueryWrapper<SeckillOrder>().in(SeckillOrder::getActivityId, activityIds));
        Map<Long, Integer> soldByActivity = new HashMap<>();
        Map<String, Long> activityByOrderNo = new HashMap<>();
        List<Long> orderIds = new ArrayList<>();
        for (SeckillOrder record : records) {
            soldByActivity.merge(record.getActivityId(), 1, Integer::sum);
            if (record.getOrderId() != null) {
                orderIds.add(record.getOrderId());
            }
        }

        // 2) 订单号映射：stock_log 以 order.order_no 记账，不以 order.id
        if (!orderIds.isEmpty()) {
            Map<Long, String> orderNoById = orderMapper.selectBatchIds(orderIds.stream().distinct().toList())
                    .stream()
                    .filter(o -> o.getOrderNo() != null)
                    .collect(Collectors.toMap(Order::getId, Order::getOrderNo, (a, b) -> a));
            for (SeckillOrder record : records) {
                String orderNo = record.getOrderId() == null ? null : orderNoById.get(record.getOrderId());
                if (orderNo != null) {
                    activityByOrderNo.put(orderNo, record.getActivityId());
                }
            }
        }

        // 3) 流水账：按 (业务单号, 商品) 聚合净变动，正=入库、负=出库
        Map<Long, Integer> ledgerChangeByActivity = new HashMap<>();
        if (!activityByOrderNo.isEmpty()) {
            QueryWrapper<StockLog> wrapper = new QueryWrapper<>();
            wrapper.select("biz_no", "product_id", "SUM(change_qty) AS qty")
                    .in("biz_no", new ArrayList<>(activityByOrderNo.keySet()))
                    .in("biz_type", LEDGER_BIZ_TYPES)
                    .groupBy("biz_no", "product_id");
            for (Map<String, Object> row : stockLogMapper.selectMaps(wrapper)) {
                String bizNo = Objects.toString(row.get("biz_no"), null);
                Long productId = toLong(row.get("product_id"));
                Long activityId = bizNo == null ? null : activityByOrderNo.get(bizNo);
                if (activityId == null) {
                    continue;
                }
                SeckillActivity activity = activityMap.get(activityId);
                // 秒杀单只有一行商品，仍按活动商品过滤，避免同单号异常数据串账
                if (activity == null || !Objects.equals(activity.getProductId(), productId)) {
                    continue;
                }
                ledgerChangeByActivity.merge(activityId, toInt(row.get("qty")), Integer::sum);
            }
        }

        // 4) 逐活动出报告行
        List<SeckillReconcileRowVO> rows = new ArrayList<>(activities.size());
        for (SeckillActivity activity : activities) {
            int sold = soldByActivity.getOrDefault(activity.getId(), 0);
            int remaining = activity.getSeckillStock() == null ? 0 : activity.getSeckillStock();
            int initial = resolveInitialStock(activity, sold, remaining);

            int expectedRemaining = initial - sold;
            int quotaDiff = remaining - expectedRemaining;
            int stockOut = -ledgerChangeByActivity.getOrDefault(activity.getId(), 0);
            int ledgerDiff = sold - stockOut;
            int maxAbs = Math.max(Math.abs(quotaDiff), Math.abs(ledgerDiff));
            int diff = Math.abs(quotaDiff) >= Math.abs(ledgerDiff) ? quotaDiff : ledgerDiff;
            String grade = maxAbs < warnThreshold ? "OK" : (maxAbs < blockThreshold ? "WARN" : "BLOCK");
            String severity = "OK".equals(grade) ? "INFO" : grade;

            SeckillReconcileRowVO row = new SeckillReconcileRowVO();
            row.setEventDay(ScheduleZone.today());
            row.setSeverity(severity);
            row.setGrade(grade);
            row.setActivityId(activity.getId());
            row.setTitle(activity.getTitle());
            row.setInitialStock(initial);
            row.setSoldCount(sold);
            row.setStockOutQty(stockOut);
            row.setRemainingStock(remaining);
            row.setExpectedRemaining(expectedRemaining);
            row.setQuotaDiff(quotaDiff);
            row.setLedgerDiff(ledgerDiff);
            row.setDiff(diff);
            row.setDetail(buildDetail(initial, sold, remaining, stockOut, quotaDiff, ledgerDiff, diff,
                    activity.getTitle()));
            rows.add(row);
        }
        return rows;
    }

    /** 取或建立对账基线：没有基线时按「当前剩余 + 已成交」推定，只回填一次 */
    private int resolveInitialStock(SeckillActivity activity, int sold, int remaining) {
        if (activity.getInitialStock() != null) {
            return activity.getInitialStock();
        }
        int inferred = remaining + sold;
        int updated = seckillActivityMapper.update(null, new LambdaUpdateWrapper<SeckillActivity>()
                .eq(SeckillActivity::getId, activity.getId())
                .isNull(SeckillActivity::getInitialStock)
                .set(SeckillActivity::getInitialStock, inferred));
        if (updated > 0) {
            activity.setInitialStock(inferred);
            return inferred;
        }
        // 并发下已被其他实例回填：以库里的值为准
        SeckillActivity fresh = seckillActivityMapper.selectById(activity.getId());
        return fresh != null && fresh.getInitialStock() != null ? fresh.getInitialStock() : inferred;
    }

    // ==================== 事件 ↔ 报告行 ====================

    private static String buildDetail(int initial, int sold, int remaining, int stockOut,
                                      int quotaDiff, int ledgerDiff, int diff, String title) {
        // 数字段放在前面、活动名放最后：detail 超长被截断时只可能截掉标题，不影响下钻解析
        return "投放" + initial + "；成交" + sold + "；剩余" + remaining
                + "；流水出库" + stockOut + "；额度差" + quotaDiff + "；流水差" + ledgerDiff
                + "；总差异" + diff + "；活动「" + (title == null ? "" : title) + "」";
    }

    private SeckillReconcileRowVO fromEvent(DataQualityEvent event) {
        SeckillReconcileRowVO row = new SeckillReconcileRowVO();
        row.setEventId(event.getId());
        row.setEventDay(event.getEventDay());
        row.setCreatedAt(event.getCreatedAt());
        row.setStatus(event.getStatus());
        row.setSeverity(event.getSeverity());
        // INFO 是对账通过（差异 0）的历史留痕，对外按 OK 展示
        row.setGrade("INFO".equals(event.getSeverity()) ? "OK" : event.getSeverity());
        row.setDetail(event.getDetail());
        String bizKey = event.getBizKey();
        if (bizKey != null && bizKey.startsWith(BIZ_PREFIX)) {
            try {
                row.setActivityId(Long.valueOf(bizKey.substring(BIZ_PREFIX.length())));
            } catch (NumberFormatException ignored) {
                // 业务键异常时仍返回事件原文，不因解析失败丢掉历史
            }
        }
        String detail = event.getDetail();
        if (detail != null) {
            row.setInitialStock(number(detail, "投放"));
            row.setSoldCount(number(detail, "成交"));
            row.setRemainingStock(number(detail, "剩余"));
            row.setStockOutQty(number(detail, "流水出库"));
            row.setQuotaDiff(number(detail, "额度差"));
            row.setLedgerDiff(number(detail, "流水差"));
            row.setDiff(number(detail, "总差异"));
            int sold = row.getSoldCount() == null ? 0 : row.getSoldCount();
            int initial = row.getInitialStock() == null ? 0 : row.getInitialStock();
            row.setExpectedRemaining(initial - sold);
        }
        return row;
    }

    /** 从 detail 里取指定键后的整数（我们自己写入的固定格式） */
    private static Integer number(String detail, String key) {
        Matcher matcher = Pattern.compile(key + "(-?\\d+)").matcher(detail);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }

    private static Long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static int toInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
