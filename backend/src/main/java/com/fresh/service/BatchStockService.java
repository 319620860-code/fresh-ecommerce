package com.fresh.service;

import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.PurchaseOrder;

import java.time.LocalDate;
import java.util.List;

/**
 * 批次级库存服务（生鲜 FEFO）。
 *
 * <p>约定：商品 {@code product.stock} 仍是可售总量的权威值，批次 {@code available_qty}
 * 为其构成明细；所有库存变动入口都必须同步批次，保持「批次合计 = 商品库存」。</p>
 *
 * <p>调用顺序（下单/损耗/退货等"先扣商品库存"的路径）：</p>
 * <ol>
 *   <li>先用 {@link #ensureBatches(Product)} 对齐存量（把未被批次覆盖的库存补成期初批次）；</li>
 *   <li>再做商品库存 CAS 扣减；</li>
 *   <li>最后调用批次扣减方法（只消费批次，不再自我修复，避免二次扣减）。</li>
 * </ol>
 */
public interface BatchStockService {

    /**
     * 对齐批次与商品库存：批次合计小于库存时补期初批次；大于库存时按到期日倒序回收多余批次。
     * 必须在商品库存扣减之前调用。
     */
    void ensureBatches(Product product);

    /** 采购入库生成/累加批次 */
    ProductBatch createFromPurchase(PurchaseOrder po);

    /** 下单扣减：按到期日升序（FEFO）扣批次，并记录订单行批次台账 */
    void deductForOrder(Long productId, int qty, Long orderId, Long orderItemId);

    /** 取消/退款回补：优先回补到原批次（按分配台账从晚到期批次开始） */
    void restoreForOrderItem(Long orderItemId, Long productId, int qty);

    /** 人工损耗/过期报废扣减（FEFO），返回首个被扣批次 id */
    Long deductManual(Long productId, int qty);

    /** 采购退货扣减：优先从该采购单对应批次扣，不足再 FEFO */
    void deductForPurchase(PurchaseOrder po, int qty);

    /**
     * 商家后台手工改库存后对齐批次：新库存高于批次合计则补手工批次，
     * 低于则按到期日倒序回收；单批次商品允许同步修正到期日。
     */
    void syncManualStock(Long productId, int newStock, LocalDate expiryDate);

    /** 用「最早到期的可用批次」刷新商品级 expiry_date（临期折扣/预警的统一口径） */
    void refreshProductExpiry(Long productId);

    /** 商品可用批次（到期日升序，供前端/追溯展示） */
    List<ProductBatch> listActive(Long productId);

    /** 商品全部批次（含已过期/已报废），按到期日升序；管理端库存追溯用 */
    List<ProductBatch> listByProduct(Long productId);

    /** 批量查询多个商品的全部批次（管理端库存总览分页时避免 N+1） */
    List<ProductBatch> listByProducts(java.util.Collection<Long> productIds);
}
