package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.BusinessOverviewVO;
import com.fresh.dto.MerchantProductForm;
import com.fresh.dto.OrderVO;
import com.fresh.dto.ProductVO;
import com.fresh.dto.ReviewAdminVO;
import com.fresh.dto.SalesTrendVO;

/**
 * 商家管理端服务：本店商品 CRUD/上下架、本店订单、经营概览、销售趋势。
 * 所有方法以 userId 定位商家，严格按 merchantId 隔离数据。
 */
public interface MerchantConsoleService {

    /** 本店商品分页（可按关键词/上架状态过滤） */
    Page<ProductVO> pageProducts(Long userId, String keyword, String status, long page, long size);

    /** 新建商品（自动归属当前商家） */
    ProductVO createProduct(Long userId, MerchantProductForm form);

    /** 编辑商品（校验归属） */
    ProductVO updateProduct(Long userId, Long productId, MerchantProductForm form);

    /** 上架/下架（校验归属） */
    void setStatus(Long userId, Long productId, Integer status);

    /** 删除商品（校验归属） */
    void removeProduct(Long userId, Long productId);

    /** 商品规格列表（P2-C2，校验商品归属；含停用规格供商家管理） */
    java.util.List<com.fresh.dto.ProductSpecVO> listProductSpecs(Long userId, Long productId);

    /** 新建商品规格（校验归属 + 同商品规格名唯一） */
    com.fresh.dto.ProductSpecVO createProductSpec(Long userId, Long productId, com.fresh.dto.ProductSpecForm form);

    /** 编辑商品规格（校验规格所属商品归属） */
    com.fresh.dto.ProductSpecVO updateProductSpec(Long userId, Long specId, com.fresh.dto.ProductSpecForm form);

    /** 删除商品规格（校验规格所属商品归属；历史订单已有快照，不受影响） */
    void removeProductSpec(Long userId, Long specId);

    /**
     * 设置商品履约模式（P0-1 零库存现采现发）：HOLD-平台持库 / DROPSHIP-产地直发。
     * 校验归属 + 模式合法性；切直发后该商品下单跳过平台库存、自动向供应商下发采购单、不开半小时达。
     */
    void setFulfillmentMode(Long userId, Long productId, String mode);

    /** 产地直发订单列表（P0-1 直发履约看板：仅本店 fulfillmentMode=DROPSHIP 的订单，最近 50 单） */
    java.util.List<OrderVO> dropshipOrders(Long userId);

    /** 本店订单分页（orderNo 用于通知定位：精确匹配单个订单） */
    Page<OrderVO> pageOrders(Long userId, String status, String orderNo, long page, long size);

    /** 本店订单导出总数（仅计数，用于行数展示与截断提示） */
    long countOrdersForExport(Long userId, String status);

    /** 本店订单 CSV 流式导出（按商家隔离），返回实际写入的数据行数 */
    long exportOrdersCsv(Long userId, String status, long maxRows, java.io.OutputStream out);

    /** 本店订单详情（含售后工单列表与待处理标记） */
    OrderVO orderDetail(Long userId, String orderNo);

    /**
     * 商家查看单笔订单收货人明文：严格校验本店归属，必须填写业务原因，每次查看写隐私审计日志。
     * 返回 orderNo/receiverName/receiverPhone/receiverAddress/auditId/operatorName/createdAt。
     */
    java.util.Map<String, Object> revealReceiver(Long userId, String orderNo, String reason);

    /** 商家端重新派单：自有渠道订单下单时未挂上骑手，运力恢复后商家手动重试调度 */
    OrderVO redispatchOrder(Long userId, String orderNo);

    /** 商家端降级：结构性不可派（超服务半径/本店无骑手）的已支付单转平台运力发单 */
    OrderVO fallbackToPlatform(Long userId, String orderNo);

    /**
     * 商家处理售后工单：APPROVE-同意退款（精准赔付）/ REJECT-拒绝。
     * 解析本店 merchantId 后委托售后工单服务，工单须属于本店且为待处理状态。
     */
    void handleAftersale(Long userId, String ticketNo, String action, String remark);

    /**
     * 商家审核退款：解析本店 merchantId 后委托订单服务执行。
     * approve=true 同意（原子退款）；false 驳回。订单须属于本店。
     */
    void auditRefund(Long userId, String orderNo, boolean approve, String remark);

    /**
     * 商家主动取消订单（P2-1 缺货关单）：
     * 待支付直接取消（回补库存/名额）；已支付未发货取消即原路退款；已发货拒绝转退款审核。
     */
    void cancelOrder(Long userId, String orderNo, String reason);

    /**
     * 拣货称重录入实重（D2 规格透明）：商家在拣货环节按秤读数录入该行商品的实际重量（克）。
     * 实重落 order_item.actual_weight，用于缺重公示与售后自动补差的比对基线。
     * 订单须属于本店，且实重为正数。
     */
    void recordActualWeight(Long userId, Long orderItemId, Integer actualWeight);

    /** 经营概览 */
    BusinessOverviewVO overview(Long userId);

    /** 销售趋势（最近 days 天） */
    SalesTrendVO salesTrend(Long userId, int days);

    /**
     * 站外投放渠道读数（最近 days 天）：按渠道短码分组的订单数与实付金额。
     * 键：days / rows[{trafficSource, orderCount, payAmount}] / totalOrders / totalAmount
     */
    java.util.Map<String, Object> trafficSources(Long userId, int days);

    /** 本店商品的评价分页 */
    Page<ReviewAdminVO> pageReviews(Long userId, Integer rating, Integer hasReply, long page, long size);

    /** 回复评价（校验本店商品归属） */
    void replyReview(Long userId, Long reviewId, String content);

    /** 查询半小时达设置（开关 + 营业时段） */
    com.fresh.dto.DeliverySettingsVO deliverySettings(Long userId);

    /** 更新半小时达设置 */
    void updateDeliverySettings(Long userId, com.fresh.dto.DeliverySettingsForm form);

    /** 店铺资料（名称/简介/联系方式/门店地址与坐标/配送半径；冷链资质与审核状态只读） */
    com.fresh.dto.ShopProfileVO shopProfile(Long userId);

    /** 更新店铺资料：没填坐标时按地址高德解析 */
    void updateShopProfile(Long userId, com.fresh.dto.ShopProfileForm form);

    /**
     * 单均履约成本核算（即时零售时效体验闭环 4c）：
     * 近 30 天履约单的配送/冷链/包装成本模型 + SLA「超时必赔」真实赔付额，
     * 输出单均成本、成本占 GMV 比例与近 7 天趋势。
     */
    com.fresh.dto.FulfillmentCostVO fulfillmentCost(Long userId);
}
