package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.SupplierQualification;
import com.fresh.dto.PurchaseVO;
import com.fresh.dto.RestockAdviceVO;
import com.fresh.dto.RestockSuggestionVO;
import com.fresh.dto.StockAlertVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.PurchaseOrder;
import com.fresh.entity.SalesDaily;
import com.fresh.entity.StockAlert;
import com.fresh.entity.Supplier;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.PurchaseOrderMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.mapper.StockAlertMapper;
import com.fresh.mapper.SupplierMapper;
import com.fresh.service.PurchaseService;
import com.fresh.service.StockAlertService;
import com.fresh.task.StockScanTask;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class StockAlertServiceImpl implements StockAlertService {

    /** 采购到货周期（天）：补货需覆盖该周期，防缺货 */
    private static final int RESTOCK_CYCLE_DAYS = 7;

    /** 安全天数（天）：在采购周期之上的余量 */
    private static final int SAFETY_DAYS = 3;

    @Autowired
    private StockAlertMapper stockAlertMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private SalesDailyMapper salesDailyMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private StockScanTask stockScanTask;

    @Autowired
    private PurchaseOrderMapper purchaseOrderMapper;

    @Autowired
    private com.fresh.mapper.ProductBatchMapper productBatchMapper;

    @Autowired
    private SupplierMapper supplierMapper;

    @Autowired
    private PurchaseService purchaseService;

    /**
     * 库存预警扫描（兼容入口）：统一委托给 {@link com.fresh.task.StockScanTask}，
     * 由后者同时处理「低库存 + 临期」两类预警并负责去重，避免两套扫描逻辑并存。
     */
    @Override
    public void scanLowStock() {
        stockScanTask.scanStockAlerts();
    }

    @Override
    public RestockAdviceVO restockAdvice(Long userId, Long productId) {
        Merchant m = resolveMerchant(userId);
        Product p = productMapper.selectById(productId);
        if (p == null || !Objects.equals(p.getMerchantId(), m.getId())) {
            throw new BizException("商品不存在或无权操作");
        }
        return computeAdvice(m, p);
    }

    /** 补货建议核心计算（单商品查询与整店建议列表共用） */
    private RestockAdviceVO computeAdvice(Merchant m, Product p) {
        Long productId = p.getId();
        int stock = p.getStock() == null ? 0 : p.getStock();
        int threshold = p.getAlertThreshold() == null || p.getAlertThreshold() < 1 ? 10 : p.getAlertThreshold();
        double avg = avgDaily(List.of(productId)).getOrDefault(productId, 0.0);
        double dts = avg > 0 ? stock / avg : 999;
        Integer shelfLeft = null;
        if (p.getExpiryDate() != null) {
            shelfLeft = (int) ChronoUnit.DAYS.between(LocalDate.now(), p.getExpiryDate());
        }

        // ===== 论文「不足与展望」4.2：ABC 分类 + 动态安全库存 + 再订货点 ROP =====
        // 1) ABC 分类：按近 14 天销售额贡献排序，A=前 70% / B=次 20% / C=后 10%
        String abcLevel = computeAbcLevel(m.getId(), productId);
        // 2) 日需求波动（近 14 天日销量标准差），用于动态安全库存
        double demandStd = demandStd(productId);
        // 3) 动态安全库存 SS = z × σ × √采购周期（z 由 ABC 服务水准决定，A 最严）
        double z = abcZ(abcLevel);
        double safetyStock = Math.ceil(z * demandStd * Math.sqrt(RESTOCK_CYCLE_DAYS));
        // 4) 再订货点 ROP = 日均 × 采购周期 + 安全库存（库存跌破此线即应补货）
        double rop = avg * RESTOCK_CYCLE_DAYS + safetyStock;

        RestockAdviceVO vo = new RestockAdviceVO();
        vo.setProductId(productId);
        vo.setProductName(p.getName());
        vo.setCurrentStock(stock);
        vo.setAlertThreshold(threshold);
        vo.setAvgDaily(round2(avg));
        vo.setDaysToStockout(round2(dts));
        vo.setShelfLeft(shelfLeft);
        vo.setAbcLevel(abcLevel);
        vo.setLeadTimeDays(RESTOCK_CYCLE_DAYS);
        vo.setSafetyStock(round2(safetyStock));
        vo.setRop(round2(Math.ceil(rop)));

        // ===== 双约束均衡 =====
        // 下界（防缺货）：补货要覆盖「采购周期 + 安全天数」
        // 上界（防损耗）：覆盖天数不得超过剩余保质期——补进来的货必须能在过期前卖完
        int cover = RESTOCK_CYCLE_DAYS + SAFETY_DAYS;
        if (shelfLeft != null) {
            cover = Math.min(cover, Math.max(shelfLeft, 0));
        }
        vo.setCoverDays(cover);

        if (shelfLeft != null && shelfLeft <= 2) {
            // 约束冲突：货还没卖出就过期 → 补货等于制造损耗
            vo.setSuggestQty(0);
            vo.setDecision("DISCOUNT");
            vo.setDecisionText("建议折扣清仓");
            vo.setReason("剩余保质期仅 " + shelfLeft + " 天，此时补货到货即面临过期，等于直接制造损耗；"
                    + "应转为临期折扣清仓，先消化现有 " + stock + " 件库存。");
        } else if (shelfLeft != null && avg > 0 && stock > avg * shelfLeft) {
            // 约束冲突：现有库存已超出保质期内可售量 → 积压风险
            vo.setSuggestQty(0);
            vo.setDecision("DISCOUNT");
            vo.setDecisionText("建议折扣清仓");
            vo.setReason("当前库存 " + stock + " 件 ÷ 日均销量 " + round2(avg) + " 件 = "
                    + round2(stock / avg) + " 天才能卖完，但剩余保质期只有 " + shelfLeft
                    + " 天——保质期内卖不完的部分将变成损耗。建议停止补货并对临期批次折扣出清。");
        } else if (avg <= 0) {
            // 无销量数据：按阈值经验水位补货
            int want = threshold * 2 - stock;
            if (want <= 0) {
                vo.setSuggestQty(0);
                vo.setDecision("NONE");
                vo.setDecisionText("暂不需要补货");
                vo.setReason("暂无近 14 天销量数据，当前库存 " + stock + " 件已不低于经验水位（阈值 "
                        + threshold + " 件的 2 倍），先观望销售情况。");
            } else {
                vo.setSuggestQty(want);
                vo.setDecision("RESTOCK");
                vo.setDecisionText("建议补货");
                vo.setReason("暂无近 14 天销量数据，按预警阈值经验值补货：补到阈值 2 倍水位，建议补 "
                        + want + " 件。");
            }
        } else {
            // 周期盘点补货：补到「覆盖目标天数 + 动态安全库存」水位（覆盖天数已被保质期封顶）
            double orderUpTo = avg * cover + safetyStock;
            int need = (int) Math.ceil(orderUpTo) - stock;
            if (need <= 0) {
                vo.setSuggestQty(0);
                vo.setDecision("NONE");
                vo.setDecisionText("暂不需要补货");
                vo.setReason("日均销量 " + round2(avg) + " 件，当前库存 " + stock
                        + " 件可售 " + round2(stock / avg) + " 天，已覆盖目标 " + cover + " 天"
                        + "（含动态安全库存 " + (int) safetyStock + " 件，ABC=" + abcLevel
                        + "），暂不需补货。");
            } else {
                vo.setSuggestQty(need);
                vo.setDecision("RESTOCK");
                vo.setDecisionText("建议补货");
                StringBuilder sb = new StringBuilder();
                sb.append("ABC 分级=").append(abcLevel)
                        .append("；动态安全库存=").append((int) safetyStock)
                        .append(" 件（z=").append(round2(z)).append(" × 日需求波动 ")
                        .append(round2(demandStd)).append(" × √采购周期 ")
                        .append(RESTOCK_CYCLE_DAYS).append("）；");
                sb.append("再订货点 ROP=").append((int) Math.ceil(rop))
                        .append(" 件（日均 ").append(round2(avg)).append(" × 采购周期 ")
                        .append(RESTOCK_CYCLE_DAYS).append(" + 安全库存）；");
                sb.append("建议补到覆盖 ").append(cover).append(" 天水位，即补 ").append(need).append(" 件。");
                if (shelfLeft != null && cover == shelfLeft) {
                    sb.append("（覆盖天数已被剩余保质期 ").append(shelfLeft)
                            .append(" 天封顶，避免补进来的货放过期变成损耗）");
                } else if (shelfLeft != null) {
                    sb.append("（剩余保质期 ").append(shelfLeft).append(" 天，可覆盖目标周期）");
                }
                vo.setReason(sb.toString());
            }
        }
        return vo;
    }

    @Override
    public List<RestockSuggestionVO> restockSuggestions(Long userId) {
        Merchant m = resolveMerchant(userId);
        java.util.Map<Long, Long> useCount = supplierUseCount(m.getId());
        // 供应商履约评分（退货率 + 到货后过期未售率）：以前排序只看合作次数，
        // 一家总是发烂货的供应商照样被优先推荐——损耗数据没有反哺采购，闭环缺最后一跳。
        List<com.fresh.algorithm.SupplierScore.Row> card = supplierCard(m.getId());
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, m.getId())
                .eq(Product::getStatus, 1));
        List<RestockSuggestionVO> out = new ArrayList<>();
        for (Product p : products) {
            RestockAdviceVO advice = computeAdvice(m, p);
            if (!"RESTOCK".equals(advice.getDecision()) || advice.getSuggestQty() == null
                    || advice.getSuggestQty() <= 0) {
                continue;
            }
            RestockSuggestionVO s = new RestockSuggestionVO();
            s.setProductId(p.getId());
            s.setProductName(p.getName());
            s.setCurrentStock(advice.getCurrentStock());
            s.setRop(advice.getRop());
            s.setSuggestQty(advice.getSuggestQty());
            s.setDecision(advice.getDecision());
            s.setDecisionText(advice.getDecisionText());
            s.setReason(advice.getReason());
            s.setAbcLevel(advice.getAbcLevel());
            s.setDaysToStockout(advice.getDaysToStockout());
            // 建议单价回退链：该商品最近一张采购单单价 → 商品成本价（都没有则 null，前端可手填）
            java.math.BigDecimal sugPrice = lastPurchasePrice(m.getId(), p.getId());
            if (sugPrice == null) {
                sugPrice = p.getCostPrice();
            }
            s.setUnitPrice(sugPrice);
            // 供应商推荐：优先沿用该商品最近一张采购单的可用供应商；无历史/资质过期时
            // 自动推荐「履约评分最好且资质有效」的供应商，让建议行开箱即可一键生成（仍可手动改选）
            Supplier rec = recommendSupplier(m, p.getId(), useCount, card);
            if (rec != null) {
                s.setSupplierId(rec.getId());
                s.setSupplierName(rec.getName());
                com.fresh.algorithm.SupplierScore.Row row = rowOf(card, rec.getId());
                if (row != null) {
                    s.setSupplierScore(row.score());
                    s.setSupplierGrade(row.grade());
                    s.setSupplierWarning(row.warning());
                }
            } else {
                s.setSupplierName("待选供应商");
            }
            out.add(s);
        }
        // 越快断货越靠前（可售天数升序），至多 10 条
        out.sort(Comparator.comparing(RestockSuggestionVO::getDaysToStockout,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return out.size() > 10 ? out.subList(0, 10) : out;
    }

    /** 建议单价回退链第一级：该商品最近一张带单价的采购单单价（无则 null） */
    private java.math.BigDecimal lastPurchasePrice(Long merchantId, Long productId) {
        PurchaseOrder last = purchaseOrderMapper.selectOne(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                .eq(PurchaseOrder::getProductId, productId)
                .isNotNull(PurchaseOrder::getUnitPrice)
                .orderByDesc(PurchaseOrder::getId).last("limit 1"));
        return last == null ? null : last.getUnitPrice();
    }

    /**
     * 推荐供应商：该商品最近采购记录的可用供应商优先（且该供应商未被评分标记为需关注）；
     * 否则取本店资质有效供应商中「履约评分最好」者，评分并列时取历史合作次数多者，再并列取 id 小。
     */
    private Supplier recommendSupplier(Merchant m, Long productId, java.util.Map<Long, Long> useCount,
                                       List<com.fresh.algorithm.SupplierScore.Row> card) {
        PurchaseOrder last = purchaseOrderMapper.selectOne(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, m.getId())
                .eq(PurchaseOrder::getProductId, productId)
                .isNotNull(PurchaseOrder::getSupplierId)
                .orderByDesc(PurchaseOrder::getId).last("limit 1"));
        LocalDate today = LocalDate.now();
        if (last != null) {
            Supplier sp = supplierMapper.selectById(last.getSupplierId());
            com.fresh.algorithm.SupplierScore.Row row = rowOf(card, last.getSupplierId());
            if (sp != null && Objects.equals(sp.getMerchantId(), m.getId())
                    && !SupplierQualification.hasExpired(sp, today)
                    && (row == null || row.recommendable())) {
                return sp;
            }
        }
        Supplier best = null;
        double bestScore = -1;
        long bestCount = -1;
        for (Supplier sp : supplierMapper.selectList(new LambdaQueryWrapper<Supplier>()
                .eq(Supplier::getMerchantId, m.getId()))) {
            if (SupplierQualification.hasExpired(sp, today)) {
                continue;
            }
            com.fresh.algorithm.SupplierScore.Row row = rowOf(card, sp.getId());
            // 需关注/D 级供应商整体降权：仍可能被选中（一家都没有时不能不推荐），但排在后面
            double score = (row == null || row.score() == null ? 50 : row.score())
                    + (row != null && row.recommendable() ? 1000 : 0);
            long c = useCount.getOrDefault(sp.getId(), 0L);
            if (score > bestScore || (score == bestScore && c > bestCount)
                    || (score == bestScore && c == bestCount && best != null && sp.getId() < best.getId())) {
                best = sp;
                bestScore = score;
                bestCount = c;
            }
        }
        return best;
    }

    /** 取某供应商的评分行（无记录返回 null） */
    private com.fresh.algorithm.SupplierScore.Row rowOf(
            List<com.fresh.algorithm.SupplierScore.Row> card, Long supplierId) {
        if (card == null || supplierId == null) {
            return null;
        }
        for (com.fresh.algorithm.SupplierScore.Row r : card) {
            if (supplierId.equals(r.supplierId())) {
                return r;
            }
        }
        return null;
    }

    /**
     * 本店供应商履约评分表。
     *
     * <p>退货量取采购单 {@code returned_qty}；损耗量取「保质期已过但批次仍有剩余」的量
     * ——Java 的 EXPIRE 流水不带 batchId 无法回溯供应商，故与镜像统一改用这个可复现定义。</p>
     */
    private List<com.fresh.algorithm.SupplierScore.Row> supplierCard(Long merchantId) {
        LocalDate today = LocalDate.now();
        Map<Long, com.fresh.algorithm.SupplierScore.Raw> raws = new LinkedHashMap<>();
        Map<Long, String> names = new LinkedHashMap<>();
        for (Supplier s : supplierMapper.selectList(new LambdaQueryWrapper<Supplier>()
                .eq(Supplier::getMerchantId, merchantId))) {
            names.put(s.getId(), s.getName());
        }
        for (PurchaseOrder po : purchaseOrderMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                // 只认已入库单：未到货的单没有履约事实，计入分母等于给新供应商白发 100 分/A 级
                // （与镜像 routes/ops.js 的 supplierScoreRows 同口径）
                .eq(PurchaseOrder::getStatus, "STOCKED")
                .isNotNull(PurchaseOrder::getSupplierId))) {
            if (po.getSupplierId() == null || !names.containsKey(po.getSupplierId())) {
                continue;
            }
            com.fresh.algorithm.SupplierScore.Raw old = raws.get(po.getSupplierId());
            int qty = po.getQuantity() == null ? 0 : po.getQuantity();
            int ret = po.getReturnedQty() == null ? 0 : po.getReturnedQty();
            raws.put(po.getSupplierId(), new com.fresh.algorithm.SupplierScore.Raw(
                    (old == null ? 0 : old.purchaseCount()) + 1,
                    (old == null ? 0 : old.purchaseQty()) + qty,
                    (old == null ? 0 : old.returnedQty()) + ret,
                    old == null ? 0 : old.lossQty()));
        }
        Map<Long, Integer> expiredLoss = new LinkedHashMap<>();
        for (com.fresh.entity.ProductBatch b : productBatchMapper.selectList(
                new LambdaQueryWrapper<com.fresh.entity.ProductBatch>()
                        .eq(com.fresh.entity.ProductBatch::getMerchantId, merchantId)
                        .isNotNull(com.fresh.entity.ProductBatch::getSupplierId)
                        .isNotNull(com.fresh.entity.ProductBatch::getExpiresAt)
                        .lt(com.fresh.entity.ProductBatch::getExpiresAt, today))) {
            if (b.getSupplierId() == null) {
                continue;
            }
            int left = b.getAvailableQty() == null ? 0 : Math.max(0, b.getAvailableQty());
            expiredLoss.merge(b.getSupplierId(), left, Integer::sum);
        }
        for (Map.Entry<Long, com.fresh.algorithm.SupplierScore.Raw> e : raws.entrySet()) {
            com.fresh.algorithm.SupplierScore.Raw r = e.getValue();
            raws.put(e.getKey(), new com.fresh.algorithm.SupplierScore.Raw(
                    r.purchaseCount(), r.purchaseQty(), r.returnedQty(),
                    expiredLoss.getOrDefault(e.getKey(), 0)));
        }
        return com.fresh.algorithm.SupplierScore.scorecard(raws, names);
    }

    @Override
    public List<com.fresh.algorithm.SupplierScore.Row> supplierScorecard(Long userId) {
        Merchant m = resolveMerchant(userId);
        return m == null ? List.of() : supplierCard(m.getId());
    }

    /** 本店采购单的供应商使用次数统计（推荐排序用） */
    private java.util.Map<Long, Long> supplierUseCount(Long merchantId) {
        return purchaseOrderMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>()
                        .eq(PurchaseOrder::getMerchantId, merchantId)
                        .isNotNull(PurchaseOrder::getSupplierId)
                        .select(PurchaseOrder::getSupplierId))
                .stream()
                .collect(java.util.stream.Collectors.groupingBy(PurchaseOrder::getSupplierId,
                        java.util.stream.Collectors.counting()));
    }

    @Override
    public PurchaseVO restockPurchase(Long userId, Long productId, Integer quantity, Long supplierId,
            java.math.BigDecimal unitPrice) {
        Merchant m = resolveMerchant(userId);
        Product p = productMapper.selectById(productId);
        if (p == null || !Objects.equals(p.getMerchantId(), m.getId())) {
            throw new BizException("商品不存在或无权操作");
        }
        RestockAdviceVO advice = computeAdvice(m, p);
        int qty = quantity == null || quantity < 1
                ? Math.max(1, advice.getSuggestQty() == null ? 1 : advice.getSuggestQty())
                : quantity;
        if (qty > 99999) {
            throw new BizException("采购数量过大，请人工核对后再下单");
        }
        if (advice.getSuggestQty() == null || advice.getSuggestQty() <= 0) {
            // 无补货建议时允许手工指定数量，但提示按建议走更稳
            qty = quantity == null || quantity < 1
                    ? Math.max(1, (p.getAlertThreshold() == null ? 10 : p.getAlertThreshold()) - (p.getStock() == null ? 0 : p.getStock()))
                    : qty;
        }
        // 供应商：显式指定优先；未指定时沿用最近采购记录的可用供应商，
        // 无历史/资质过期时自动推荐合作最多的合格供应商（过期/跨店绝不回填）
        Long effectiveSupplierId = null;
        String supplierName = null;
        String autoWarn = null;
        if (supplierId != null) {
            Supplier sp = supplierMapper.selectById(supplierId);
            if (sp == null || !Objects.equals(sp.getMerchantId(), m.getId())) {
                throw new BizException("供应商不存在或不属于本店");
            }
            if (SupplierQualification.hasExpired(sp, LocalDate.now())) {
                throw new BizException("供应商「" + sp.getName()
                        + "」资质已过期，无法生成采购单；请先在供应商档案更新营业执照/食品经营许可证有效期");
            }
            effectiveSupplierId = sp.getId();
            supplierName = sp.getName();
        } else {
            List<com.fresh.algorithm.SupplierScore.Row> card = supplierCard(m.getId());
            Supplier rec = recommendSupplier(m, productId, supplierUseCount(m.getId()), card);
            if (rec != null) {
                effectiveSupplierId = rec.getId();
                supplierName = rec.getName();
                // 自动选中的供应商若被评分标记，把提示随采购单落档，便于事后追责与换商
                com.fresh.algorithm.SupplierScore.Row autoRow = rowOf(card, rec.getId());
                autoWarn = autoRow == null ? null : autoRow.warning();
            }
        }
        String reason = advice.getReason() == null ? "" : advice.getReason();
        if (reason.length() > 180) {
            reason = reason.substring(0, 180);
        }
        String remark = "智能补货建议生成：" + advice.getDecisionText() + "；" + reason
                + (autoWarn == null ? "" : "；【履约评分提示】" + autoWarn);
        if (remark.length() > 255) {
            remark = remark.substring(0, 255);
        }
        // 单价：显式指定优先（手填）→ 最近采购单价 → 成本价；超上限拦截
        java.math.BigDecimal effectivePrice = unitPrice != null && unitPrice.compareTo(java.math.BigDecimal.ZERO) > 0
                ? unitPrice : null;
        if (effectivePrice == null) {
            effectivePrice = lastPurchasePrice(m.getId(), productId);
        }
        if (effectivePrice == null) {
            effectivePrice = p.getCostPrice();
        }
        if (effectivePrice != null && effectivePrice.compareTo(new java.math.BigDecimal("99999")) > 0) {
            throw new BizException("采购单价过大，请人工核对后再下单");
        }
        return purchaseService.create(userId, productId, qty, effectiveSupplierId, supplierName,
                effectivePrice, null, null, null, remark);
    }

    /** 由 userId 解析商家（商家端接口数据隔离） */
    private Merchant resolveMerchant(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用");
        }
        return m;
    }

    @Override
    public Page<StockAlertVO> page(Long userId, String role, String status, long page, long size) {
        // 平台管理员查全平台预警；商家按店铺隔离（防横向越权）
        List<Long> myProductIds;
        if ("ADMIN".equals(role)) {
            List<Product> all = productMapper.selectList(new LambdaQueryWrapper<Product>());
            myProductIds = all.stream().map(Product::getId).toList();
        } else {
            Merchant m = resolveMerchant(userId);
            myProductIds = productMapper.selectList(
                            new LambdaQueryWrapper<Product>().eq(Product::getMerchantId, m.getId()))
                    .stream().map(Product::getId).toList();
        }

        LambdaQueryWrapper<StockAlert> wrapper = new LambdaQueryWrapper<StockAlert>()
                .in(StockAlert::getProductId, myProductIds.isEmpty() ? List.of(0L) : myProductIds)
                .orderByDesc(StockAlert::getCreatedAt);
        if (status != null && !status.isBlank()) {
            wrapper.eq(StockAlert::getStatus, status);
        }
        Page<StockAlert> alertPage = stockAlertMapper.selectPage(new Page<>(page, size), wrapper);
        List<Long> productIds = alertPage.getRecords().stream()
                .map(StockAlert::getProductId).distinct().toList();
        Map<Long, Product> productMap = productIds.isEmpty() ? Collections.emptyMap()
                : productMapper.selectBatchIds(productIds).stream()
                        .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));

        // 联动销量预测：近 14 天日均销量 → 预计可售天数 / 断货提示
        Map<Long, Double> avgDailyMap = avgDaily(productIds);

        Page<StockAlertVO> voPage = new Page<>(alertPage.getCurrent(), alertPage.getSize(), alertPage.getTotal());
        voPage.setRecords(alertPage.getRecords().stream().map(a -> {
            StockAlertVO vo = new StockAlertVO();
            vo.setId(a.getId());
            vo.setProductId(a.getProductId());
            Product p = productMap.get(a.getProductId());
            vo.setProductName(p != null ? p.getName() : null);
            vo.setProductImage(p != null ? p.getMainImage() : null);
            vo.setAlertType(a.getAlertType());
            vo.setAlertTypeText(switch (String.valueOf(a.getAlertType())) {
                case "EXPIRING" -> "临期";
                case "EXPIRING_URGENT" -> "紧急临期";
                default -> "低库存";
            });
            vo.setRemark(a.getRemark());
            vo.setAlertThreshold(a.getAlertThreshold());
            vo.setCurrentStock(a.getCurrentStock());
            vo.setStatus(a.getStatus());
            vo.setStatusText(statusText(a.getStatus()));
            vo.setCreatedAt(a.getCreatedAt());

            double avg = avgDailyMap.getOrDefault(a.getProductId(), 0.0);
            int stock = a.getCurrentStock() == null ? 0 : a.getCurrentStock();
            double dts = avg > 0 ? stock / avg : 999;
            vo.setAvgDaily(round2(avg));
            vo.setDaysToStockout(round2(dts));
            vo.setForecastDemand(round2(avg * 7));
            vo.setStockoutHint(stockoutHint(avg, dts));
            return vo;
        }).toList());
        return voPage;
    }

    // ==================== 论文 4.2：ABC 分类 + 动态安全库存 + ROP ====================

    /**
     * ABC 分类：按近 14 天「销售额贡献」排序，累计占比前 70% 为 A 类（重点品，需最严安全库存），
     * 次 20% 为 B 类，后 10% 为 C 类（长尾品）。无销量数据时归为 C 类。
     */
    private String computeAbcLevel(Long merchantId, Long productId) {
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId).eq(Product::getStatus, 1));
        if (products.isEmpty()) {
            return "C";
        }
        Map<Long, java.math.BigDecimal> priceMap = new HashMap<>();
        for (Product p : products) {
            priceMap.put(p.getId(), p.getPrice() == null ? java.math.BigDecimal.ZERO : p.getPrice());
        }
        LocalDate today = LocalDate.now();
        List<SalesDaily> rows = salesDailyMapper.selectList(new LambdaQueryWrapper<SalesDaily>()
                .in(SalesDaily::getProductId, products.stream().map(Product::getId).toList())
                .ge(SalesDaily::getStatDate, today.minusDays(14)).lt(SalesDaily::getStatDate, today));
        Map<Long, Integer> qtySum = new HashMap<>();
        for (SalesDaily r : rows) {
            qtySum.merge(r.getProductId(), r.getQuantity() == null ? 0 : r.getQuantity(), Integer::sum);
        }
        // 各商品销售额贡献
        Map<Long, Double> revenue = new HashMap<>();
        double total = 0;
        for (Product p : products) {
            double rev = qtySum.getOrDefault(p.getId(), 0)
                    * priceMap.get(p.getId()).doubleValue();
            revenue.put(p.getId(), rev);
            total += rev;
        }
        if (total <= 0) {
            return "C";
        }
        // 按贡献降序累计
        List<Map.Entry<Long, Double>> sorted = new java.util.ArrayList<>(revenue.entrySet());
        sorted.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        double cum = 0;
        for (Map.Entry<Long, Double> e : sorted) {
            cum += e.getValue();
            double ratio = cum / total;
            if (e.getKey().equals(productId)) {
                if (ratio <= 0.70) {
                    return "A";
                } else if (ratio <= 0.90) {
                    return "B";
                }
                return "C";
            }
        }
        return "C";
    }

    /** 近 14 天该商品日销量的标准差（日需求波动 σ），无数据则返回 0。 */
    private double demandStd(Long productId) {
        LocalDate today = LocalDate.now();
        List<SalesDaily> rows = salesDailyMapper.selectList(new LambdaQueryWrapper<SalesDaily>()
                .eq(SalesDaily::getProductId, productId)
                .ge(SalesDaily::getStatDate, today.minusDays(14)).lt(SalesDaily::getStatDate, today));
        if (rows.size() < 2) {
            return 0;
        }
        double mean = rows.stream().mapToInt(r -> r.getQuantity() == null ? 0 : r.getQuantity()).average().orElse(0);
        double var = rows.stream().mapToInt(r -> r.getQuantity() == null ? 0 : r.getQuantity())
                .mapToDouble(v -> (v - mean) * (v - mean)).average().orElse(0);
        return Math.sqrt(var);
    }

    /** ABC 对应的安全系数 z（服务水平：A≈95% / B≈90% / C≈85%）。 */
    private double abcZ(String abc) {
        return switch (abc) {
            case "A" -> 1.65;
            case "B" -> 1.28;
            default -> 1.04;
        };
    }

    /** 近 14 天各商品日均销量 */
    private Map<Long, Double> avgDaily(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        LocalDate today = LocalDate.now();
        List<SalesDaily> rows = salesDailyMapper.selectList(new LambdaQueryWrapper<SalesDaily>()
                .in(SalesDaily::getProductId, productIds)
                .ge(SalesDaily::getStatDate, today.minusDays(14))
                .lt(SalesDaily::getStatDate, today));
        Map<Long, Integer> sold = new HashMap<>();
        for (SalesDaily r : rows) {
            sold.merge(r.getProductId(), r.getQuantity() == null ? 0 : r.getQuantity(), Integer::sum);
        }
        Map<Long, Double> map = new HashMap<>();
        for (Long pid : productIds) {
            map.put(pid, sold.getOrDefault(pid, 0) / 14.0);
        }
        return map;
    }

    private String stockoutHint(double avgDaily, double dts) {
        if (avgDaily <= 0) {
            return "近期无销量，暂无断货风险";
        }
        long d = Math.round(dts);
        if (dts < 7) {
            return "⚠ 预计约 " + d + " 天后缺货";
        }
        if (dts < 14) {
            return "预计约 " + d + " 天后缺货";
        }
        return "可售约 " + d + " 天，库存充足";
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    @Override
    @Transactional
    public void handle(Long alertId, Long operatorUserId, String role) {
        StockAlert alert = stockAlertMapper.selectById(alertId);
        if (alert == null) {
            throw new BizException("预警记录不存在");
        }
        // 平台管理员可处理任意预警；商家仅限本店铺商品（防横向越权）
        if (!"ADMIN".equals(role)) {
            Merchant m = resolveMerchant(operatorUserId);
            Product p = productMapper.selectById(alert.getProductId());
            if (p == null || !Objects.equals(p.getMerchantId(), m.getId())) {
                throw new BizException("无权处理该预警");
            }
        }
        if (!"PENDING".equals(alert.getStatus())) {
            throw new BizException("该预警已处理");
        }
        alert.setStatus("HANDLED");
        alert.setHandledBy(operatorUserId);
        alert.setHandledAt(LocalDateTime.now());
        stockAlertMapper.updateById(alert);
    }

    private String statusText(String status) {
        return switch (status) {
            case "PENDING" -> "待处理";
            case "HANDLED" -> "已处理";
            case "IGNORED" -> "已忽略";
            default -> status;
        };
    }
}
