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
        batch.setStatus(1);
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
                        .set(ProductBatch::getStatus, 1));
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
        batch.setStatus(1);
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
                    .set(ProductBatch::getStatus, 1));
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
        List<Deduction> deductions = consume(productId, qty, false);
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
        if (!allocations.isEmpty()) {
            List<Long> batchIds = allocations.stream().map(OrderItemBatch::getBatchId).distinct().toList();
            List<ProductBatch> batches = batchMapper.selectBatchIds(batchIds);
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
            batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, a.getBatchId())
                    .setSql("available_qty = available_qty + " + take)
                    .set(ProductBatch::getStatus, 1));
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
            batch.setExpiresAt(p == null ? null : p.getExpiryDate());
            batch.setStatus(1);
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
            int updated = batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, own.getId())
                    .ge(ProductBatch::getAvailableQty, take)
                    .setSql("available_qty = available_qty - " + take
                            + ", status = CASE WHEN available_qty - " + take + " > 0 THEN 1 ELSE 0 END"));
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
            batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, batches.get(0).getId())
                    .set(ProductBatch::getExpiresAt, expiryDate));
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
            batch.setExpiresAt(expiryDate != null ? expiryDate : p.getExpiryDate());
            batch.setStatus(1);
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

    /**
     * 按到期日消费批次并返回扣减明细。
     *
     * @param latestFirst true=从晚到期批次开始回收（库存下调对齐时用，避免误伤临期批次）
     */
    private List<Deduction> consume(Long productId, int qty, boolean latestFirst) {
        if (qty <= 0) {
            return List.of();
        }
        String order = latestFirst
                ? "ORDER BY (expires_at IS NULL) ASC, expires_at DESC, id DESC"
                : "ORDER BY (expires_at IS NULL) ASC, expires_at ASC, id ASC";
        List<ProductBatch> batches = batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                .eq(ProductBatch::getProductId, productId)
                .gt(ProductBatch::getAvailableQty, 0)
                .last(order));
        List<Deduction> result = new ArrayList<>();
        int remaining = qty;
        for (ProductBatch b : batches) {
            if (remaining <= 0) {
                break;
            }
            int take = Math.min(remaining, nz(b.getAvailableQty()));
            int updated = batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                    .eq(ProductBatch::getId, b.getId())
                    .ge(ProductBatch::getAvailableQty, take)
                    .setSql("available_qty = available_qty - " + take
                            + ", status = CASE WHEN available_qty - " + take + " > 0 THEN 1 ELSE 0 END"));
            if (updated == 1) {
                result.add(new Deduction(b.getId(), take));
                remaining -= take;
            }
        }
        if (remaining > 0) {
            throw new BizException("批次库存不足（还差 " + remaining + " 件），请先补录批次库存");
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

    private record Deduction(Long batchId, int qty) {
    }
}
