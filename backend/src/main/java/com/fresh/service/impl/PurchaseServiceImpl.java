package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.SupplierQualification;
import com.fresh.dto.PurchaseBatchForm;
import com.fresh.dto.PurchaseBatchVO;
import com.fresh.dto.PurchaseStatsVO;
import com.fresh.dto.PurchaseVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.PurchaseOrder;
import com.fresh.entity.StockAlert;
import com.fresh.entity.Supplier;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductBatchMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.PurchaseOrderMapper;
import com.fresh.mapper.StockAlertMapper;
import com.fresh.mapper.SupplierMapper;
import com.fresh.service.PurchaseService;
import com.fresh.service.StockLogService;
import com.fresh.service.BatchStockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 采购入库：创建采购单 → 入库加库存 → 联动解除库存预警。
 */
@Service
public class PurchaseServiceImpl implements PurchaseService {

    @Autowired
    private PurchaseOrderMapper purchaseOrderMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private ProductBatchMapper batchMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private StockAlertMapper stockAlertMapper;
    @Autowired
    private SupplierMapper supplierMapper;

    @Autowired
    private StockLogService stockLogService;

    @Autowired
    private BatchStockService batchStockService;

    @Autowired
    private com.fresh.service.ColdChainService coldChainService;

    @Autowired(required = false)
    private com.fresh.common.SimpleCache cache;

    /** 由 userId 解析商家 id（与商家中心其它接口一致） */
    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用");
        }
        return m.getId();
    }

    @Override
    @Transactional
    public PurchaseVO create(Long userId, Long productId, Integer quantity, Long supplierId, String supplier,
                             BigDecimal unitPrice, String batchNo, LocalDateTime producedAt,
                             LocalDateTime expiresAt, String remark) {
        Long merchantId = resolveMerchantId(userId);
        return createInternal(merchantId, userId, productId, quantity, supplierId, supplier,
                unitPrice, batchNo, producedAt, expiresAt, remark, null);
    }

    @Override
    @Transactional
    public List<PurchaseVO> batchCreate(Long userId, PurchaseBatchForm form) {
        Long merchantId = resolveMerchantId(userId);
        if (form.getItems() == null || form.getItems().isEmpty()) {
            throw new BizException("请至少添加一行采购明细");
        }
        // 批内共享一个主单号，每行 purchase_no = 主单号-行序号，前缀相同便于归组展示
        String baseNo = "CG" + System.currentTimeMillis()
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 4).toUpperCase();
        List<PurchaseVO> out = new ArrayList<>(form.getItems().size());
        int seq = 1;
        for (PurchaseBatchForm.Item it : form.getItems()) {
            if (it.getProductId() == null) {
                throw new BizException("第 " + seq + " 行未选择商品");
            }
            out.add(createInternal(merchantId, userId, it.getProductId(), it.getQuantity(),
                    form.getSupplierId(), form.getSupplier(), it.getUnitPrice(),
                    it.getBatchNo(), it.getProducedAt(), it.getExpiresAt(), form.getRemark(),
                    baseNo + "-" + String.format("%02d", seq)));
            seq++;
        }
        return out;
    }

    @Override
    @Transactional
    public PurchaseVO dispatch(Long merchantId, Long productId, Integer quantity, String orderNo) {
        Product p = productMapper.selectById(productId);
        if (p == null || !p.getMerchantId().equals(merchantId)) {
            throw new BizException("直发商品不存在或不属于该商家");
        }
        if (!"DROPSHIP".equals(p.getFulfillmentMode())) {
            throw new BizException("仅产地直发商品可自动下发采购单");
        }
        int qty = quantity == null || quantity < 1 ? 1 : quantity;
        // 供应商沿用：该商品最近一张采购单的供应商；落库前复核归属与资质有效期——
        // 无效供应商不落单（宁缺毋滥，绝不静默容忍非法引用），置「待补选」由商家在采购单上补选
        Long supplierId = null;
        String supplierName = "产地直发供应商（待补选）";
        PurchaseOrder last = purchaseOrderMapper.selectOne(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                .eq(PurchaseOrder::getProductId, productId)
                .isNotNull(PurchaseOrder::getSupplierId)
                .orderByDesc(PurchaseOrder::getId).last("limit 1"));
        if (last != null) {
            Supplier sp = supplierMapper.selectById(last.getSupplierId());
            if (sp != null && merchantId.equals(sp.getMerchantId())
                    && !SupplierQualification.hasExpired(sp, LocalDate.now())) {
                supplierId = sp.getId();
                supplierName = sp.getName();
            }
        }
        PurchaseOrder po = new PurchaseOrder();
        po.setPurchaseNo("CG" + System.currentTimeMillis()
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 4).toUpperCase());
        po.setMerchantId(merchantId);
        po.setProductId(productId);
        po.setQuantity(qty);
        po.setSupplierId(supplierId);
        po.setSupplier(supplierName);
        po.setUnitPrice(p.getCostPrice());
        po.setStatus("PENDING");
        po.setRemark("产地直发订单 " + orderNo + " 自动下发（P0-1 现采现发，跳过平台库存）");
        purchaseOrderMapper.insert(po);
        return toVO(po, p);
    }

    private PurchaseVO createInternal(Long merchantId, Long userId, Long productId, Integer quantity,
                                      Long supplierId, String supplier, BigDecimal unitPrice, String batchNo,
                                      LocalDateTime producedAt, LocalDateTime expiresAt, String remark,
                                      String purchaseNo) {
        Product p = productMapper.selectById(productId);
        if (p == null || !p.getMerchantId().equals(merchantId)) {
            throw new BizException("商品不存在或不属于本店");
        }
        int qty = quantity == null || quantity < 1 ? 1 : quantity;
        PurchaseOrder po = new PurchaseOrder();
        // 单号加随机后缀：毫秒时间戳在并发创建时可能重复（CG+currentTimeMillis 撞车）
        po.setPurchaseNo(purchaseNo != null ? purchaseNo
                : "CG" + System.currentTimeMillis()
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 4).toUpperCase());
        po.setMerchantId(merchantId);
        po.setProductId(productId);
        po.setQuantity(qty);
        // 供应商：优先用 supplierId 联动供应商档案，兼容自由文本 supplier。
        // 建档供应商与改单/入库同一口径：必须属本店且资质未过期，否则拒绝建单——
        // 原先此处对无效/过期供应商静默忽略，会生成一张必然卡在入库的采购单。
        if (supplierId != null) {
            Supplier sp = supplierMapper.selectById(supplierId);
            if (sp == null || !merchantId.equals(sp.getMerchantId())) {
                throw new BizException("供应商不存在或不属于本店");
            }
            if (SupplierQualification.hasExpired(sp, LocalDate.now())) {
                throw new BizException("供应商「" + sp.getName()
                        + "」资质已过期，无法用于采购单；请先更新证照有效期");
            }
            po.setSupplierId(sp.getId());
            po.setSupplier(sp.getName());
        } else if (supplier != null && !supplier.isBlank()) {
            po.setSupplier(supplier);
        }
        po.setUnitPrice(unitPrice);
        po.setBatchNo(batchNo);
        po.setProducedAt(producedAt);
        po.setExpiresAt(expiresAt);
        po.setStatus("PENDING");
        po.setRemark(remark);
        purchaseOrderMapper.insert(po);
        // 批次级保质期：用最早批次到期日刷新商品级 expiryDate（临期预警据此反映 FIFO 最早批次）
        if (expiresAt != null) {
            LocalDate batchExpiry = expiresAt.toLocalDate();
            if (p.getExpiryDate() == null || batchExpiry.isBefore(p.getExpiryDate())) {
                productMapper.update(null, new LambdaUpdateWrapper<Product>()
                        .eq(Product::getId, productId)
                        .set(Product::getExpiryDate, batchExpiry));
            }
        }
        return toVO(po, p);
    }

    @Override
    public Page<PurchaseVO> pageByUser(Long userId, String status, long page, long size) {
        Long merchantId = resolveMerchantId(userId);
        LambdaQueryWrapper<PurchaseOrder> wrapper = new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                .orderByDesc(PurchaseOrder::getCreatedAt);
        if (status != null && !status.isBlank()) {
            wrapper.eq(PurchaseOrder::getStatus, status);
        }
        Page<PurchaseOrder> p = purchaseOrderMapper.selectPage(new Page<>(page, size), wrapper);
        Map<Long, Product> productMap = productMap(p.getRecords());
        Page<PurchaseVO> vo = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        vo.setRecords(p.getRecords().stream()
                .map(r -> toVO(r, productMap.get(r.getProductId())))
                .toList());
        return vo;
    }

    @Override
    @Transactional
    public PurchaseVO updatePending(Long userId, Long purchaseId, Long supplierId, BigDecimal unitPrice) {
        Long merchantId = resolveMerchantId(userId);
        PurchaseOrder po = purchaseOrderMapper.selectById(purchaseId);
        if (po == null || !merchantId.equals(po.getMerchantId())) {
            throw new BizException("采购单不存在");
        }
        if (!"PENDING".equals(po.getStatus())) {
            throw new BizException("仅待入库的采购单可修改供应商/单价");
        }
        Long newSupplierId = null;
        String newSupplier = null;
        if (supplierId != null) {
            Supplier sp = supplierMapper.selectById(supplierId);
            if (sp == null || !merchantId.equals(sp.getMerchantId())) {
                throw new BizException("供应商不存在或不属于本店");
            }
            if (SupplierQualification.hasExpired(sp, LocalDate.now())) {
                throw new BizException("供应商「" + sp.getName()
                        + "」资质已过期，无法用于采购单；请先更新证照有效期");
            }
            newSupplierId = sp.getId();
            newSupplier = sp.getName();
        }
        if (unitPrice != null && unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("采购单价必须大于 0");
        }
        // CAS：仅 PENDING 可改，防与入库/作废并发覆盖
        int claimed = purchaseOrderMapper.update(null, new LambdaUpdateWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getId, purchaseId)
                .eq(PurchaseOrder::getStatus, "PENDING")
                .set(PurchaseOrder::getSupplierId, newSupplierId)
                .set(PurchaseOrder::getSupplier, newSupplier)
                .set(PurchaseOrder::getUnitPrice, unitPrice));
        if (claimed == 0) {
            throw new BizException("采购单状态已变更，请刷新后重试");
        }
        PurchaseOrder fresh = purchaseOrderMapper.selectById(purchaseId);
        return toVO(fresh, productMapper.selectById(fresh.getProductId()));
    }

    @Override
    @Transactional
    public PurchaseVO receive(Long userId, Long purchaseId) {
        Long merchantId = resolveMerchantId(userId);
        PurchaseOrder po = purchaseOrderMapper.selectById(purchaseId);
        if (po == null || !po.getMerchantId().equals(merchantId)) {
            throw new BizException("采购单不存在");
        }
        if (!"PENDING".equals(po.getStatus())) {
            throw new BizException("该采购单已入库");
        }
        // 冷链温控准入：温区最近采样超温时暂停收货（与发货拦截同口径，防止"带病入库"；
        // 放在 CAS 抢占之前，校验失败不产生任何状态变更）
        coldChainService.assertStorable(po.getProductId());
        // 供应商资质准入：任一证件已过期则拦截入库（未录入资质的历史供应商放行，不阻塞存量业务）
        if (po.getSupplierId() != null) {
            Supplier supplier = supplierMapper.selectById(po.getSupplierId());
            if (SupplierQualification.hasExpired(supplier, LocalDate.now())) {
                throw new BizException("供应商「" + supplier.getName()
                        + "」资质已过期，禁止入库；请先在供应商档案更新营业执照/食品经营许可证有效期");
            }
        }
        // CAS 抢占入库资格：仅 PENDING → STOCKED 成功才继续，防重复提交导致库存重复入库
        int claimed = purchaseOrderMapper.update(null, new LambdaUpdateWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getId, purchaseId)
                .eq(PurchaseOrder::getStatus, "PENDING")
                .set(PurchaseOrder::getStatus, "STOCKED")
                .set(PurchaseOrder::getStockedAt, LocalDateTime.now()));
        if (claimed == 0) {
            throw new BizException("该采购单已入库或状态已变更，请刷新后重试");
        }
        // 入库前快照（用于移动加权平均成本价计算）。
        // 必须 FOR UPDATE 锁住商品行：成本价是「读快照→算→写回」的复合更新，
        // 与并发入库的 stock 自增不在同一原子单元时，后写会覆盖前写的加权结果
        // （实测两张各 100 件、单价 10/30 的采购单并发入库，12 轮中 5 轮成本价落在 10 或 30，
        // 而非理论值 20——库存对、成本错，损耗金额与品类毛利随之失真，T23）。
        Product before = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .eq(Product::getId, po.getProductId())
                .last("FOR UPDATE"));
        // 入库：库存 += 数量（原子更新，确保库存正确）
        productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, po.getProductId())
                .setSql("stock = stock + " + po.getQuantity()));
        // 移动加权平均成本价：newCost = (oldCost*oldStock + unitPrice*qty) / (oldStock+qty)
        if (po.getUnitPrice() != null) {
            BigDecimal oldStock = BigDecimal.valueOf(before.getStock() == null ? 0 : before.getStock());
            // 历史行为 NULL 成本价时按本次进价记账：把已有库存按 0 成本加权会把成本系统性算低
            BigDecimal oldCost = before.getCostPrice() == null ? po.getUnitPrice() : before.getCostPrice();
            BigDecimal addQty = BigDecimal.valueOf(po.getQuantity());
            BigDecimal newStock = oldStock.add(addQty);
            BigDecimal newCost = newStock.compareTo(BigDecimal.ZERO) > 0
                    ? oldCost.multiply(oldStock).add(po.getUnitPrice().multiply(addQty))
                        .divide(newStock, 4, RoundingMode.HALF_UP)
                    : po.getUnitPrice();
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, po.getProductId())
                    .set(Product::getCostPrice, newCost));
        }
        // 记账：采购入库（生成批次并回写 batch_id，形成"批次→采购单→供应商"追溯链）
        var batch = batchStockService.createFromPurchase(po);
        stockLogService.record(po.getProductId(), po.getQuantity(), "PURCHASE_IN",
                po.getPurchaseNo(), "采购入库", userId, batch.getId());
        po.setStatus("STOCKED");
        po.setStockedAt(LocalDateTime.now());

        // 联动：补货到位 → 解除该商品的低库存预警（临期预警不在此处解除：
        // 入库不改保质期，临期状态仍由商家处理或商品编辑刷新 expiryDate 后自然解除）
        List<StockAlert> pending = stockAlertMapper.selectList(new LambdaQueryWrapper<StockAlert>()
                .eq(StockAlert::getProductId, po.getProductId())
                .eq(StockAlert::getAlertType, "LOW_STOCK")
                .eq(StockAlert::getStatus, "PENDING"));
        for (StockAlert a : pending) {
            a.setStatus("HANDLED");
            a.setHandledBy(userId);
            a.setHandledAt(LocalDateTime.now());
            stockAlertMapper.updateById(a);
        }

        Product p = productMapper.selectById(po.getProductId());
        // D7 缓存一致性：入库改了库存/成本价，失效商品详情缓存（60s TTL 兜底）
        evictProductCaches(po.getProductId());
        return toVO(po, p);
    }

    /** 商品相关缓存失效：热销榜 + 详情（供入库/退货等改库存的路径复用） */
    private void evictProductCaches(Long productId) {
        if (cache != null) {
            cache.evict("product:detail:" + productId);
        }
        cache.evictPrefix("product:hot:");
    }

    @Override
    @Transactional
    public PurchaseVO cancel(Long userId, Long purchaseId) {
        Long merchantId = resolveMerchantId(userId);
        PurchaseOrder po = purchaseOrderMapper.selectById(purchaseId);
        if (po == null || !po.getMerchantId().equals(merchantId)) {
            throw new BizException("采购单不存在");
        }
        if (!"PENDING".equals(po.getStatus())) {
            throw new BizException("仅待入库的采购单可以作废");
        }
        // CAS 抢占作废资格：仅 PENDING → CANCELLED 成功才继续，防重复提交
        int claimed = purchaseOrderMapper.update(null, new LambdaUpdateWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getId, purchaseId)
                .eq(PurchaseOrder::getStatus, "PENDING")
                .set(PurchaseOrder::getStatus, "CANCELLED"));
        if (claimed == 0) {
            throw new BizException("该采购单状态已变更，请刷新后重试");
        }
        po.setStatus("CANCELLED");
        return toVO(po, productMapper.selectById(po.getProductId()));
    }

    @Override
    @Transactional
    public PurchaseVO returnPurchase(Long userId, Long purchaseId, Integer quantity, String reason) {
        Long merchantId = resolveMerchantId(userId);
        // 行锁：退货是「读已退数量 → 判上限 → 写回」的复合更新，两个并发请求
        // 若都基于旧 returned_qty 判断会同时通过、累计超退。锁住采购单行后串行化。
        PurchaseOrder po = purchaseOrderMapper.selectOne(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getId, purchaseId)
                .last("FOR UPDATE"));
        if (po == null || !po.getMerchantId().equals(merchantId)) {
            throw new BizException("采购单不存在");
        }
        if (!"STOCKED".equals(po.getStatus())) {
            throw new BizException("仅已入库的采购单可以退货");
        }
        if (quantity == null || quantity < 1) {
            throw new BizException("退货数量至少为 1");
        }
        int returned = po.getReturnedQty() == null ? 0 : po.getReturnedQty();
        if (returned + quantity > po.getQuantity()) {
            throw new BizException("退货数量超过可退数量（本单采购 " + po.getQuantity()
                    + " 件，已退 " + returned + " 件）");
        }
        // 先对齐批次存量，再扣商品库存，最后从该采购单对应批次扣减
        Product returnProduct = productMapper.selectById(po.getProductId());
        if (returnProduct == null) {
            throw new BizException("商品不存在");
        }
        batchStockService.ensureBatches(returnProduct);
        // 库存原子扣减：库存不足时拒绝，避免把库存登记成负数
        int deducted = productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, po.getProductId())
                .ge(Product::getStock, quantity)
                .setSql("stock = stock - " + quantity));
        if (deducted == 0) {
            throw new BizException("当前库存不足，无法退货该数量");
        }
        batchStockService.deductForPurchase(po, quantity);
        // 记账：采购退货（负向流水）
        stockLogService.record(po.getProductId(), -quantity, "PURCHASE_RETURN",
                po.getPurchaseNo(), "采购退货" + (reason == null || reason.isBlank() ? "" : "：" + reason), userId);
        // 累计退货量：条件更新兜底（行锁外的极端并发下也不能超过采购量），0 行说明已超退
        int returnedRows = purchaseOrderMapper.update(null, new LambdaUpdateWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getId, purchaseId)
                .apply("returned_qty + " + quantity + " <= quantity")
                .setSql("returned_qty = returned_qty + " + quantity));
        if (returnedRows == 0) {
            throw new BizException("退货数量超过可退数量，请刷新后重试");
        }
        po.setReturnedQty(returned + quantity);
        // D7 缓存一致性：退货扣减库存，失效商品详情缓存
        evictProductCaches(po.getProductId());
        return toVO(po, productMapper.selectById(po.getProductId()));
    }

    @Override
    public PurchaseStatsVO stats(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        PurchaseStatsVO vo = new PurchaseStatsVO();
        Map<String, Object> sum = purchaseOrderMapper.summaryByMerchant(merchantId);
        vo.setTotalAmount(toBd(sum.get("totalAmount")));
        vo.setPendingAmount(toBd(sum.get("pendingAmount")));
        vo.setCancelledAmount(toBd(sum.get("cancelledAmount")));
        vo.setStockedCount(toInt(sum.get("stockedCount")));
        vo.setPendingCount(toInt(sum.get("pendingCount")));
        vo.setCancelledCount(toInt(sum.get("cancelledCount")));
        vo.setSupplierRank(purchaseOrderMapper.supplierRank(merchantId).stream().map(m -> {
            PurchaseStatsVO.SupplierStat s = new PurchaseStatsVO.SupplierStat();
            s.setSupplierId(toLong(m.get("supplierId")));
            s.setSupplierName(m.get("supplierName") == null ? "未指定" : String.valueOf(m.get("supplierName")));
            s.setAmount(toBd(m.get("amount")));
            s.setCount(toInt(m.get("cnt")));
            return s;
        }).toList());
        vo.setTrend(purchaseOrderMapper.dailyTrend(merchantId).stream().map(m -> {
            PurchaseStatsVO.TrendPoint t = new PurchaseStatsVO.TrendPoint();
            t.setDate(String.valueOf(m.get("day")));
            t.setAmount(toBd(m.get("amount")));
            return t;
        }).toList());
        return vo;
    }

    @Override
    public List<PurchaseBatchVO> batches(Long userId, Long productId) {
        Long merchantId = resolveMerchantId(userId);
        LambdaQueryWrapper<PurchaseOrder> w = new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                .eq(PurchaseOrder::getStatus, "STOCKED")
                .isNotNull(PurchaseOrder::getExpiresAt)
                .orderByAsc(PurchaseOrder::getExpiresAt);
        if (productId != null) {
            w.eq(PurchaseOrder::getProductId, productId);
        }
        List<PurchaseOrder> list = purchaseOrderMapper.selectList(w);
        Map<Long, Product> pm = productMap(list);
        // 批次库存事实在 product_batch：订单售出、退货回补、到期自动报废都会改 available_qty；
        // 只用 quantity-returnedQty 会让「批次库存」在自动报废后仍显示有货。无批次记录的历史单回退旧口径。
        Map<Long, ProductBatch> batchByPurchase = list.isEmpty() ? Map.of()
                : batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                        .in(ProductBatch::getPurchaseId, list.stream().map(PurchaseOrder::getId).toList()))
                .stream().filter(x -> x.getPurchaseId() != null)
                .collect(Collectors.toMap(ProductBatch::getPurchaseId, b -> b, (a, b) -> a));
        LocalDate today = LocalDate.now();
        return list.stream().map(po -> {
            PurchaseBatchVO b = new PurchaseBatchVO();
            b.setId(po.getId());
            b.setPurchaseNo(po.getPurchaseNo());
            b.setBatchNo(po.getBatchNo());
            b.setProductId(po.getProductId());
            Product p = pm.get(po.getProductId());
            b.setProductName(p != null ? p.getName() : null);
            b.setQuantity(po.getQuantity());
            int ret = po.getReturnedQty() == null ? 0 : po.getReturnedQty();
            ProductBatch batch = batchByPurchase.get(po.getId());
            b.setRemaining(batch != null
                    ? (batch.getAvailableQty() == null ? 0 : batch.getAvailableQty())
                    : po.getQuantity() - ret);
            b.setSupplier(po.getSupplier());
            b.setProducedAt(po.getProducedAt());
            b.setExpiresAt(po.getExpiresAt());
            if (po.getExpiresAt() != null) {
                b.setDaysLeft(ChronoUnit.DAYS.between(today, po.getExpiresAt().toLocalDate()));
            }
            return b;
        }).toList();
    }

    private static BigDecimal toBd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal bd) return bd;
        return new BigDecimal(o.toString());
    }

    private static int toInt(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        return Integer.parseInt(o.toString());
    }

    private static Long toLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        return Long.parseLong(o.toString());
    }

    private Map<Long, Product> productMap(List<PurchaseOrder> records) {        List<Long> ids = records.stream().map(PurchaseOrder::getProductId).distinct().toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return productMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
    }

    private PurchaseVO toVO(PurchaseOrder po, Product p) {
        PurchaseVO vo = new PurchaseVO();
        vo.setId(po.getId());
        vo.setPurchaseNo(po.getPurchaseNo());
        vo.setProductId(po.getProductId());
        if (p != null) {
            vo.setProductName(p.getName());
            vo.setProductImage(p.getMainImage());
        }
        vo.setQuantity(po.getQuantity());
        vo.setSupplierId(po.getSupplierId());
        vo.setSupplier(po.getSupplier());
        vo.setUnitPrice(po.getUnitPrice());
        // 采购金额 = 单价 × 数量（单价为空时记为 null）
        if (po.getUnitPrice() != null && po.getQuantity() != null) {
            vo.setAmount(po.getUnitPrice().multiply(BigDecimal.valueOf(po.getQuantity())));
        }
        vo.setBatchNo(po.getBatchNo());
        vo.setProducedAt(po.getProducedAt());
        vo.setExpiresAt(po.getExpiresAt());
        vo.setStatus(po.getStatus());
        vo.setStatusText(switch (po.getStatus() == null ? "" : po.getStatus()) {
            case "STOCKED" -> "已入库";
            case "CANCELLED" -> "已作废";
            default -> "待入库";
        });
        vo.setReturnedQty(po.getReturnedQty());
        vo.setRemark(po.getRemark());
        vo.setCreatedAt(po.getCreatedAt());
        vo.setStockedAt(po.getStockedAt());
        return vo;
    }
}
