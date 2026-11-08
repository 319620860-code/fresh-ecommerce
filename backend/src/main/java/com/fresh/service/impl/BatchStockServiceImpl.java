package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.OrderItemBatch;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.PurchaseOrder;
import com.fresh.mapper.OrderItemBatchMapper;
import com.fresh.mapper.ProductBatchMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.BatchStockService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 批次库存实现：FEFO 扣减 + 订单行批次台账 + 商品到期日派生。
 */
@Service
public class BatchStockServiceImpl implements BatchStockService {

    private static final Logger log = LoggerFactory.getLogger(BatchStockServiceImpl.class);

    private static final String BATCH_INIT = "INIT";

    @Autowired
    private ProductBatchMapper batchMapper;

    @Autowired
    private OrderItemBatchMapper itemBatchMapper;

    @Autowired
    private ProductMapper productMapper;

    @Override
    @Transactional
    public void ensureBatches(Product product) {
        if (product == null || product.getId() == null) {
            return;
        }
        int stock = nz(product.getStock());
        int sum = sumAvailable(product.getId());
        int diff = stock - sum;
        if (diff == 0) {
            return;
        }
        if (diff < 0) {
            consume(product.getId(), -diff, true);
            return;
        }
        ProductBatch batch = new ProductBatch();
        batch.setMerchantId(product.getMerchantId());
        batch.setProductId(product.getId());
        batch.setBatchNo(BATCH_INIT);
        batch.setQuantity(diff);
        batch.setAvailableQty(diff);
        batch.setProducedAt(product.getProductionDate());
        batch.setExpiresAt(product.getExpiryDate());
        batch.setStatus(statusOf(product.getExpiryDate()));
        try {
            batchMapper.insert(batch);
        } catch (DuplicateKeyException e) {
            // 并发补期初批次：以已存在批次为准，补足差额
            ProductBatch exist = batchMapper.selectOne(new LambdaQueryWrapper<ProductBatch>()
                    .eq(ProductBatch::getProductId, product.getId())
                    .eq(ProductBatch::getBatchNo, BATCH_INIT)
                    .last("limit 1"));
            int retry = stock - sumAvailable(product.getId());
            if (exist != null && retry > 0) {
                batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                        .eq(ProductBatch::getId, exist.getId())
                        .setSql("quantity = quantity + " + retry + ", available_qty = available_qty + " + retry)
                        .set(ProductBatch::getStatus, statusOf(exist.getExpiresAt())));
            }
        }
    }

    @Override
    @Transactional
    public ProductBatch createFromPurchase(PurchaseOrder po) {
        Product p = productMapper.selectById(po.getProductId());
        if (p == null) {
            throw new BizException("商品不存在");
        }
        LocalDate produced = po.getProducedAt() != null
                ? po.getProducedAt().toLocalDate() : p.getProductionDate();
        LocalDate expires = po.getExpiresAt() != null ? po.getExpiresAt().toLocalDate() : null;
        if (expires == null && produced != null && p.getShelfLifeDays() != null) {
            expires = produced.plusDays(p.getShelfLifeDays());
        }
        if (expires == null) {
            expires = p.getExpiryDate();
        }
        String batchNo = po.getBatchNo() != null && !po.getBatchNo().isBlank()
                ? po.getBatchNo() : "PO-" + po.getPurchaseNo(); 
        int qty = nz(po.getQuantity());
        ProductBatch batch = new ProductBatch();
        batch.setMerchantId(po.getMerchantId());
        batch.setProductId(po.getProductId());
        batch.setPurchaseId(po.getId());
        batch.setSupplierId(po.getSupplierId());
        batch.setBatchNo(batchNo);
        batch.setQuantity(qty);
        batch.setAvailableQty(qty);
        batch.setProducedAt(produced);
        batch.setExpiresAt(expires);
        batch.setUnitCost(po.getUnitPrice());
        batch.setStatus(statusOf(expires));
        try {
            batchMapper.insert(batch);
        } catch (DuplicateKeyException e) {
            ProductBatch exist = batchMapper.selectOne(new LambdaQueryWrapper<ProductBatch>()
                    .eq(ProductBatch::getProductId, po.getProductId())
                    .eq(ProductBatch::getBatchNo, batchNo)
                    .last("limit 1"));
            if (exist == null) {
                throw new BizException("批次写入失败，请重试");
            }
            batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, exist.getId())
                    .setSql("quantity = quantity + " + qty + ", available_qty = available_qty + " + qty)
                    .set(ProductBatch::getStatus, statusOf(exist.getExpiresAt())));
            batch = batchMapper.selectById(exist.getId());
        }
        refreshProductExpiry(po.getProductId());
        return batch;
    }

    @Override
    @Transactional
    public void deductForOrder(Long productId, int qty, Long orderId, Long orderItemId) {
        if (qty <= 0) {
            return;
        }
        // 出售只允许动未过期批次：过期库存必须由过期报废任务下账，不能从这里出库
        List<Deduction> deductions = consume(productId, qty, false, true);
        for (Deduction d : deductions) {
            OrderItemBatch ib = new OrderItemBatch();
            ib.setOrderId(orderId);
            ib.setOrderItemId(orderItemId);
            ib.setProductId(productId);
            ib.setBatchId(d.batchId());
            ib.setQuantity(d.qty());
            try {
                itemBatchMapper.insert(ib);
            } catch (DuplicateKeyException e) {
                itemBatchMapper.update(null, new LambdaUpdateWrapper<OrderItemBatch>()
                        .eq(OrderItemBatch::getOrderItemId, orderItemId)
                        .eq(OrderItemBatch::getBatchId, d.batchId())
                        .setSql("quantity = quantity + " + d.qty()));
            }
        }
        refreshProductExpiry(productId);
    }

    @Override
    @Transactional
    public void restoreForOrderItem(Long orderItemId, Long productId, int qty) {
        if (qty <= 0 || orderItemId == null) {
            return;
        }
        List<OrderItemBatch> allocations = itemBatchMapper.selectList(
                new LambdaQueryWrapper<OrderItemBatch>()
                        .eq(OrderItemBatch::getOrderItemId, orderItemId)
                        .gt(OrderItemBatch::getQuantity, 0));
        // batches 必须在循环外可见（按到期日排序与判断过期都要用），且要能进 lambda，故用 final 一次赋值
        final List<ProductBatch> batches;
        if (allocations.isEmpty()) {
            batches = List.of();
        } else {
            List<Long> batchIds = allocations.stream().map(OrderItemBatch::getBatchId).distinct().toList();
            batches = batchMapper.selectBatchIds(batchIds);
            Comparator<OrderItemBatch> latestExpiryFirst = Comparator
                    .comparing((OrderItemBatch a) -> expiryOf(batches, a.getBatchId()),
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(OrderItemBatch::getId, Comparator.reverseOrder());
            allocations.sort(latestExpiryFirst);
        }
        int remaining = qty;
        for (OrderItemBatch a : allocations) {
            if (remaining <= 0) {
                break;
            }
            int take = Math.min(remaining, nz(a.getQuantity()));
            LocalDate expiresAt = expiryOf(batches, a.getBatchId());
            boolean expired = expiresAt != null && expiresAt.isBefore(LocalDate.now());
            // 回补到过期批次只做账（available_qty 增加，保证批次合计=商品库存），但 status 保持 0：
            // 否则过期库存会被重新当成可售批次，等于把已报废的生鲜又放回货架
            batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, a.getBatchId())
                    .setSql("available_qty = available_qty + " + take)
                    .set(ProductBatch::getStatus, expired ? 0 : 1));
            int left = nz(a.getQuantity()) - take;
            if (left <= 0) {
                itemBatchMapper.deleteById(a.getId());
            } else {
                a.setQuantity(left);
                itemBatchMapper.updateById(a);
            }
            remaining -= take;
        }
        if (remaining > 0) {
            // 历史订单无批次台账（或批次已被清理）：补一个回补批次，保证批次合计 = 商品库存
            Product p = productMapper.selectById(productId);
            ProductBatch batch = new ProductBatch();
            batch.setMerchantId(p == null ? null : p.getMerchantId());
            batch.setProductId(productId);
            batch.setBatchNo("RESTORE-" + System.nanoTime());
            batch.setQuantity(remaining);
            batch.setAvailableQty(remaining);
            batch.setProducedAt(p == null ? null : p.getProductionDate());
            LocalDate restoreExpiry = p == null ? null : p.getExpiryDate();
            batch.setExpiresAt(restoreExpiry);
            // 补录批次沿商品到期日：已过期同样只入账不置为可售
            batch.setStatus(restoreExpiry != null && restoreExpiry.isBefore(LocalDate.now()) ? 0 : 1);
            batchMapper.insert(batch);
        }
        refreshProductExpiry(productId);
    }

    @Override
    @Transactional
    public Long deductManual(Long productId, int qty) {
        if (qty <= 0) {
            return null;
        }
        List<Deduction> deductions = consume(productId, qty, false);
        refreshProductExpiry(productId);
        return deductions.isEmpty() ? null : deductions.get(0).batchId();
    }

    @Override
    @Transactional
    public void deductForPurchase(PurchaseOrder po, int qty) {
        if (qty <= 0) {
            return;
        }
        int remaining = qty;
        ProductBatch own = batchMapper.selectOne(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getPurchaseId, po.getId())
                .gt(ProductBatch::getAvailableQty, 0)
                .last("limit 1"));
        if (own != null) {
            int take = Math.min(remaining, nz(own.getAvailableQty()));
            // 过期批次即便有余量也不可售；未过期时余量是否还有决定 status
            String nextStatus = isExpired(own.getExpiresAt())
                    ? "0" : "CASE WHEN available_qty - " + take + " > 0 THEN 1 ELSE 0 END";
            int updated = batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, own.getId())
                    .ge(ProductBatch::getAvailableQty, take)
                    .setSql("status = " + nextStatus + ", available_qty = available_qty - " + take));
            if (updated == 1) {
                remaining -= take;
            }
        }
        if (remaining > 0) {
            consume(po.getProductId(), remaining, false);
        }
        refreshProductExpiry(po.getProductId());
    }

    @Override
    @Transactional
    public void syncManualStock(Long productId, int newStock, LocalDate expiryDate) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            return;
        }
        List<ProductBatch> batches = batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId));
        // 单批次商品：商家显式改到期日视为数据修正
        if (expiryDate != null && batches.size() == 1) {
            ProductBatch only = batches.get(0);
            batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, only.getId())
                    .set(ProductBatch::getExpiresAt, expiryDate)
                    // 到期日被改到过去时同步置为不可售，避免批次状态仍停留在 1
                    .set(ProductBatch::getStatus, isExpired(expiryDate) || nz(only.getAvailableQty()) <= 0 ? 0 : 1));
        }
        int sum = batches.stream().mapToInt(b -> nz(b.getAvailableQty())).sum();
        int diff = newStock - sum;
        if (diff > 0) {
            ProductBatch batch = new ProductBatch();
            batch.setMerchantId(p.getMerchantId());
            batch.setProductId(productId);
            batch.setBatchNo("MANUAL-" + System.nanoTime());
            batch.setQuantity(diff);
            batch.setAvailableQty(diff);
            batch.setProducedAt(p.getProductionDate());
            LocalDate batchExpiry = expiryDate != null ? expiryDate : p.getExpiryDate();
            batch.setExpiresAt(batchExpiry);
            batch.setStatus(statusOf(batchExpiry));
            batchMapper.insert(batch);
        } else if (diff < 0) {
            consume(productId, -diff, true);
        }
        refreshProductExpiry(productId);
    }

    @Override
    @Transactional
    public void refreshProductExpiry(Long productId) {
        Long total = batchMapper.selectCount(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId));
        if (total == null || total == 0) {
            return; // 尚无批次记录：保留历史到期日，等首次库存变动时再对齐
        }
        ProductBatch earliest = batchMapper.selectOne(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId)
                .gt(ProductBatch::getAvailableQty, 0)
                .isNotNull(ProductBatch::getExpiresAt)
                .last("ORDER BY expires_at ASC, id ASC LIMIT 1"));
        LocalDate expiry = earliest == null ? null : earliest.getExpiresAt();
        productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, productId)
                .set(Product::getExpiryDate, expiry));
    }

    @Override
    public List<ProductBatch> listActive(Long productId) {
        return batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId)
                .gt(ProductBatch::getAvailableQty, 0)
                .last("ORDER BY (expires_at IS NULL) ASC, expires_at ASC, id ASC"));
    }

    @Override
    public List<ProductBatch> listByProduct(Long productId) {
        return listByProducts(List.of(productId));
    }

    @Override
    public List<ProductBatch> listByProducts(java.util.Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return List.of();
        }
        return batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                .in(ProductBatch::getProductId, productIds)
                .last("ORDER BY (expires_at IS NULL) ASC, expires_at ASC, id ASC"));
    }

    private List<Deduction> consume(Long productId, int qty, boolean latestFirst) {
        return consume(productId, qty, latestFirst, false);
    }

    /**
     * 按到期日消费批次并返回扣减明细。
     *
     * @param latestFirst true=从晚到期批次开始回收（库存下调对齐时用，避免误伤临期批次）
     * @param sellableOnly true=只允许消费未过期批次（出售口径；盘点/报废/采购退货仍可用过期批次）
     */
    private List<Deduction> consume(Long productId, int qty, boolean latestFirst, boolean sellableOnly) {
        if (qty <= 0) {
            return List.of();
        }
        String order = latestFirst
                ? "ORDER BY (expires_at IS NULL) ASC, expires_at DESC, id DESC"
                : "ORDER BY (expires_at IS NULL) ASC, expires_at ASC, id ASC";
        LambdaQueryWrapper<ProductBatch> wrapper = new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId)
                .gt(ProductBatch::getAvailableQty, 0);
        if (sellableOnly) {
            // 到期日为空按「无保质期」处理；已过期批次一律不可售
            wrapper.and(w -> w.isNull(ProductBatch::getExpiresAt)
                    .or().ge(ProductBatch::getExpiresAt, LocalDate.now()));
        }
        wrapper.last(order);
        List<ProductBatch> batches = batchMapper.selectList(wrapper);
        List<Deduction> result = new ArrayList<>();
        int remaining = qty;
        for (ProductBatch b : batches) {
            if (remaining <= 0) {
                break;
            }
            int take = Math.min(remaining, nz(b.getAvailableQty()));
            // SET 子句按从左到右求值：status 必须先于 available_qty 计算，否则会拿扣减后的余量判断，导致有货批次被误置为 0
            // 过期批次一律置 0，避免盘点/退货等非出售口径把已报废批次复活为可售
            String nextStatus = isExpired(b.getExpiresAt())
                    ? "0" : "CASE WHEN available_qty - " + take + " > 0 THEN 1 ELSE 0 END";
            int updated = batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, b.getId())
                    .ge(ProductBatch::getAvailableQty, take)
                    .setSql("status = " + nextStatus + ", available_qty = available_qty - " + take));
            if (updated == 1) {
                result.add(new Deduction(b.getId(), take));
                remaining -= take;
            }
        }
        if (remaining > 0) {
            throw new BizException(sellableOnly
                    ? "可售批次库存不足（还差 " + remaining + " 件），过期批次不可出库"
                    : "批次库存不足（还差 " + remaining + " 件），请先补录批次库存");
        }
        return result;
    }

    private int sumAvailable(Long productId) {
        List<ProductBatch> batches = batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId));
        return batches.stream().mapToInt(b -> nz(b.getAvailableQty())).sum();
    }

    private LocalDate expiryOf(List<ProductBatch> batches, Long batchId) {
        for (ProductBatch b : batches) {
            if (b.getId().equals(batchId)) {
                return b.getExpiresAt();
            }
        }
        return null;
    }

    private int nz(Integer v) {
        return v == null ? 0 : v;
    }

    /** 批次是否已过到期日（null 视为无保质期） */
    private boolean isExpired(LocalDate expiresAt) {
        return expiresAt != null && expiresAt.isBefore(LocalDate.now());
    }

    /** 批次状态只由到期日决定：已过期一律 0（不可售），避免回补/调整把报废批次复活 */
    private int statusOf(LocalDate expiresAt) {
        return isExpired(expiresAt) ? 0 : 1;
    }

    private record Deduction(Long batchId, int qty) {
    }
}
