package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.BusinessOverviewVO;
import com.fresh.dto.DeliverySettingsForm;
import com.fresh.dto.DeliverySettingsVO;
import com.fresh.dto.ImageAuditVO;
import com.fresh.dto.MerchantProductForm;
import com.fresh.dto.NotificationVO;
import com.fresh.dto.OrderVO;
import com.fresh.dto.PricingSuggestionVO;
import com.fresh.dto.ProductSpecForm;
import com.fresh.dto.ProductSpecVO;
import com.fresh.dto.ProductVO;
import com.fresh.dto.ReviewAdminVO;
import com.fresh.dto.RiderCapacityVO;
import com.fresh.dto.SalesForecastVO;
import com.fresh.dto.SlaAlertVO;
import com.fresh.dto.SalesTrendVO;
import com.fresh.dto.SlaOverviewVO;
import com.fresh.service.DynamicPricingService;
import com.fresh.service.FulfillmentSlaService;
import com.fresh.service.ImageAuditService;
import com.fresh.service.LossAdvisorService;
import com.fresh.service.MerchantConsoleService;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import com.fresh.service.RiderCapacityService;
import com.fresh.service.SalesForecastService;
import com.fresh.service.SlaAlertService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.servlet.http.HttpServletResponse;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商家管理端接口。整个模块需登录且角色为 MERCHANT（由 @RequireRole + RoleInterceptor 统一校验）。
 */
@RestController
@RequestMapping("/api/merchant")
@RequireRole(value = "MERCHANT", message = "仅商家可访问该模块")
public class MerchantConsoleController {

    @Autowired
    private MerchantConsoleService merchantConsoleService;

    @Autowired
    private com.fresh.service.ProductPriceAuditService productPriceAuditService;

    @Autowired
    private SalesForecastService salesForecastService;

    @Autowired
    private DynamicPricingService dynamicPricingService;

    @Autowired
    private FulfillmentSlaService fulfillmentSlaService;

    @Autowired
    private ImageAuditService imageAuditService;

    @Autowired
    private SlaAlertService slaAlertService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private RiderCapacityService riderCapacityService;

    /** 本店商品分页 */
    @GetMapping("/products")
    public Result<Page<ProductVO>> products(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(merchantConsoleService.pageProducts(UserContext.getUserId(), keyword, status, page, size));
    }

    /** 新建商品 */
    @PostMapping("/products")
    public Result<ProductVO> create(@RequestBody @Valid MerchantProductForm form) {
        return Result.success(merchantConsoleService.createProduct(UserContext.getUserId(), form));
    }

    /**
     * 编辑商品（P0-3）：改价在同一个事务内写 product_price_log（source=MANUAL、operator_id=当前商家账号）。
     * 毛利护栏：新价低于成本价返回业务错误且价格不变、不写日志；
     * 低于「成本价 × (1+毛利下限)」保存成功，并在返回的 ProductVO 中带 priceWarningCode=MARGIN_BELOW_FLOOR。
     */
    @PutMapping("/products/{id}")
    public Result<ProductVO> update(@PathVariable Long id, @RequestBody @Valid MerchantProductForm form) {
        return Result.success(merchantConsoleService.updateProduct(UserContext.getUserId(), id, form));
    }

    /** 商品改价历史（P0-3）：谁、何时、原价、新价、来源；严格限本店商品 */
    @GetMapping("/products/{id}/price-logs")
    public Result<List<com.fresh.dto.PriceLogVO>> priceLogs(
            @PathVariable Long id,
            @RequestParam(defaultValue = "50") int limit) {
        return Result.success(productPriceAuditService.list(UserContext.getUserId(), id, limit));
    }

    /** 上架/下架 */
    @PutMapping("/products/{id}/status")
    public Result<Void> setStatus(@PathVariable Long id, @RequestParam Integer status) {
        merchantConsoleService.setStatus(UserContext.getUserId(), id, status);
        return Result.success();
    }

    /** 删除商品 */
    @DeleteMapping("/products/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        merchantConsoleService.removeProduct(UserContext.getUserId(), id);
        return Result.success();
    }

    /** 商品规格列表（P2-C2 轻量规格；含停用规格，供商家管理） */
    @GetMapping("/products/{id}/specs")
    public Result<List<ProductSpecVO>> productSpecs(@PathVariable Long id) {
        return Result.success(merchantConsoleService.listProductSpecs(UserContext.getUserId(), id));
    }

    /** 新建商品规格（库存仍由商品共享，规格只承载名称/属性/价格） */
    @PostMapping("/products/{id}/specs")
    public Result<ProductSpecVO> createProductSpec(@PathVariable Long id, @RequestBody @Valid ProductSpecForm form) {
        return Result.success(merchantConsoleService.createProductSpec(UserContext.getUserId(), id, form));
    }

    /** 编辑商品规格 */
    @PutMapping("/specs/{specId}")
    public Result<ProductSpecVO> updateProductSpec(@PathVariable Long specId, @RequestBody @Valid ProductSpecForm form) {
        return Result.success(merchantConsoleService.updateProductSpec(UserContext.getUserId(), specId, form));
    }

    /** 删除商品规格（历史订单已有规格快照） */
    @DeleteMapping("/specs/{specId}")
    public Result<Void> removeProductSpec(@PathVariable Long specId) {
        merchantConsoleService.removeProductSpec(UserContext.getUserId(), specId);
        return Result.success();
    }

    /** 设置商品履约模式（P0-1 零库存现采现发）：HOLD-平台持库 / DROPSHIP-产地直发 */
    @PutMapping("/products/{id}/fulfillment-mode")
    public Result<Void> setFulfillmentMode(@PathVariable Long id, @RequestParam String mode) {
        merchantConsoleService.setFulfillmentMode(UserContext.getUserId(), id, mode);
        return Result.success();
    }

    /** 产地直发订单列表（P0-1 直发履约看板） */
    @GetMapping("/fulfillment/dropship-orders")
    public Result<java.util.List<OrderVO>> dropshipOrders() {
        return Result.success(merchantConsoleService.dropshipOrders(UserContext.getUserId()));
    }

    /** 本店订单分页 */
    @GetMapping("/orders")
    public Result<Page<OrderVO>> orders(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(merchantConsoleService.pageOrders(UserContext.getUserId(), status, orderNo, page, size));
    }

    /**
     * 本店订单 CSV 导出（商家隔离）：服务端按 created_at desc, id desc 稳定翻页（每页 500）流式写出，
     * 不把全量装进内存；超过 10 万行时停止并在文件末尾标注「已按上限截断」。
     * 行数与截断标记通过响应头返回，供前端提示。
     */
    @GetMapping("/orders/export")
    public void exportOrders(@RequestParam(required = false) String status,
                             HttpServletResponse response) throws java.io.IOException {
        long total = merchantConsoleService.countOrdersForExport(UserContext.getUserId(), status);
        boolean truncated = total > OrderService.MERCHANT_EXPORT_MAX_ROWS;
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"merchant-orders.csv\"");
        response.setHeader("X-Export-Rows",
                String.valueOf(Math.min(total, OrderService.MERCHANT_EXPORT_MAX_ROWS)));
        response.setHeader("X-Export-Truncated", String.valueOf(truncated));
        merchantConsoleService.exportOrdersCsv(UserContext.getUserId(), status,
                OrderService.MERCHANT_EXPORT_MAX_ROWS, response.getOutputStream());
    }

    /** 查询半小时达设置 */
    @GetMapping("/delivery-settings")
    public Result<DeliverySettingsVO> deliverySettings() {
        return Result.success(merchantConsoleService.deliverySettings(UserContext.getUserId()));
    }

    /** 店铺资料（名称/简介/联系方式/门店地址与坐标/配送半径） */
    @GetMapping("/shop")
    public Result<com.fresh.dto.ShopProfileVO> shopProfile() {
        return Result.success(merchantConsoleService.shopProfile(UserContext.getUserId()));
    }

    /** 更新店铺资料：没填坐标时后端按地址解析 */
    @PutMapping("/shop")
    public Result<Void> updateShopProfile(@RequestBody @Valid com.fresh.dto.ShopProfileForm form) {
        merchantConsoleService.updateShopProfile(UserContext.getUserId(), form);
        return Result.success();
    }

    /** 更新半小时达设置 */
    @PutMapping("/delivery-settings")
    public Result<Void> updateDeliverySettings(@RequestBody @Valid DeliverySettingsForm form) {
        merchantConsoleService.updateDeliverySettings(UserContext.getUserId(), form);
        return Result.success();
    }

    /** 本店骑手运力视图（空闲/占用 + 每人在途单数，论文 4.4 调度引擎） */
    @GetMapping("/riders/capacity")
    public Result<RiderCapacityVO> riderCapacity() {
        return Result.success(riderCapacityService.overviewByUser(UserContext.getUserId()));
    }

    /** 本店订单详情（含售后工单列表） */
    @GetMapping("/orders/{orderNo}")
    public Result<OrderVO> orderDetail(@PathVariable String orderNo) {
        return Result.success(merchantConsoleService.orderDetail(UserContext.getUserId(), orderNo));
    }

    /**
     * 查看收货人明文：必须填写业务原因，逐次写 MERCHANT_ORDER 审计日志；仅本店订单。
     * 与 Mock POST /api/merchant/orders/:orderNo/reveal-receiver 同路径同语义。
     */
    @PostMapping("/orders/{orderNo}/reveal-receiver")
    public Result<java.util.Map<String, Object>> revealReceiver(
            @PathVariable String orderNo,
            @RequestBody(required = false) java.util.Map<String, Object> body) {
        String reason = body == null || body.get("reason") == null ? "" : String.valueOf(body.get("reason"));
        return Result.success(merchantConsoleService.revealReceiver(UserContext.getUserId(), orderNo, reason));
    }

    /** 重新派单：自有渠道订单下单时未挂上骑手（运力满载/骑手离线等），商家手动重试调度引擎 */
    @PostMapping("/orders/{orderNo}/redispatch")
    public Result<OrderVO> redispatch(@PathVariable String orderNo) {
        return Result.success(merchantConsoleService.redispatchOrder(UserContext.getUserId(), orderNo));
    }

    /** 转平台运力：超服务半径/本店无骑手等结构性不可派单，改由平台骑手配送 */
    @PostMapping("/orders/{orderNo}/fallback-platform")
    public Result<OrderVO> fallbackToPlatform(@PathVariable String orderNo) {
        return Result.success(merchantConsoleService.fallbackToPlatform(UserContext.getUserId(), orderNo));
    }

    /**
     * 商家处理售后工单。body: { "action": "APPROVE" | "REJECT", "remark": "处理说明" }
     * APPROVE 同意退款（精准赔付，不取消订单）；REJECT 拒绝。仅待处理工单可操作。
     */
    @PostMapping("/aftersale/{ticketNo}/handle")
    public Result<Void> handleAftersale(@PathVariable String ticketNo,
                                        @RequestBody(required = false) java.util.Map<String, Object> body) {
        Object action = body == null ? null : body.get("action");
        Object remark = body == null ? null : body.get("remark");
        merchantConsoleService.handleAftersale(UserContext.getUserId(), ticketNo,
                action == null ? null : String.valueOf(action),
                remark == null ? null : String.valueOf(remark));
        return Result.success();
    }

    /**
     * 审核退款申请。body: { "approve": true, "remark": "同意退款" }
     * approve=true 同意（原子执行退款）；false 驳回（用户可再次申请）。
     */
    @PostMapping("/orders/{orderNo}/refund/audit")
    public Result<Void> auditRefund(@PathVariable String orderNo, @RequestBody java.util.Map<String, Object> body) {
        Object approveObj = body == null ? null : body.get("approve");
        boolean approve = Boolean.TRUE.equals(approveObj)
                || "true".equals(String.valueOf(approveObj)) || "1".equals(String.valueOf(approveObj));
        Object remarkObj = body == null ? null : body.get("remark");
        merchantConsoleService.auditRefund(UserContext.getUserId(), orderNo, approve,
                remarkObj == null ? null : String.valueOf(remarkObj));
        return Result.success();
    }

    /**
     * 商家主动取消订单（P2-1 缺货关单）。body: { "reason": "缺货，无法履约" }
     * 待支付：直接取消并回补库存；已支付未发货：取消即原路退款；已发货：拒绝（走退款审核）。
     */
    @PostMapping("/orders/{orderNo}/cancel")
    public Result<Void> cancelOrder(@PathVariable String orderNo,
                                    @RequestBody(required = false) java.util.Map<String, Object> body) {
        Object reasonObj = body == null ? null : body.get("reason");
        merchantConsoleService.cancelOrder(UserContext.getUserId(), orderNo,
                reasonObj == null ? null : String.valueOf(reasonObj));
        return Result.success();
    }

    /**
     * 拣货称重录入实重（D2 规格透明）。body: { "actualWeight": 540 }
     * 商家在拣货环节按秤读数录入（克），用于缺重公示与售后自动补差比对。
     */
    @PostMapping("/order-items/{orderItemId}/weight")
    public Result<Void> recordActualWeight(@PathVariable Long orderItemId,
                                           @RequestBody java.util.Map<String, Object> body) {
        Object w = body == null ? null : body.get("actualWeight");
        Integer actualWeight = null;
        if (w instanceof Number n) {
            actualWeight = n.intValue();
        } else if (w != null) {
            actualWeight = Integer.valueOf(String.valueOf(w));
        }
        merchantConsoleService.recordActualWeight(UserContext.getUserId(), orderItemId, actualWeight);
        return Result.success();
    }

    /** 经营概览 */
    @Autowired
    private LossAdvisorService lossAdvisorService;

    @Autowired
    private com.fresh.service.StockLogService stockLogService;

    /**
     * 损耗结构表（归因驱动改进）：按报损原因聚合数量/货值/占比，给出占比最高者与对应动作。
     * 竞品用它决定"改订货参数、找供应商还是调陈列动线"，此前只能看到损耗总量。
     * 路径挂在 /api/merchant 下（不是 /api/merchant/stock-logs/…）：镜像与前端调的都是
     * `/api/merchant/loss/structure`，方法当初建在 StockLogController 里就自带了类级前缀，
     * 结果 Java 侧 404、损耗结构卡只在演示后端能用——同一功能两套路由，换后端就瘸。
     */
    @GetMapping("/loss/structure")
    public Result<com.fresh.algorithm.LossReasons.Structure> lossStructure(
            @RequestParam(required = false) Integer days) {
        return Result.success(stockLogService.lossStructure(UserContext.getUserId(), days));
    }

    /**
     * 损耗机制指标（临期去化率 / 到期报废率）：闭环作用点的可观测口径。
     * 刻意不叫"提升度"——提升度需要反事实基线，单店流水给不出，这里只报能算的数。
     */
    @GetMapping("/loss/metrics")
    public Result<com.fresh.algorithm.LossMetrics.Summary> lossMetrics(
            @RequestParam(required = false) Integer days) {
        return Result.success(stockLogService.lossMetrics(UserContext.getUserId(), days));
    }

    /** 损耗顾问简报：临期风险聚合（在险货值 / 预计回收 / 优先动作） */
    @RequireRole("MERCHANT")
    @GetMapping("/loss-advisor/brief")
    public Result<java.util.Map<String, Object>> lossBrief() {
        return Result.success(lossAdvisorService.brief(UserContext.getUserId()));
    }

    @GetMapping("/overview")
    public Result<BusinessOverviewVO> overview() {
        return Result.success(merchantConsoleService.overview(UserContext.getUserId()));
    }

    // ==================== 资金：结算与提现（P3-2） ====================

    @Autowired
    private com.fresh.service.MerchantFundService merchantFundService;

    @Autowired
    private com.fresh.mapper.MerchantMapper merchantMapper;

    /**
     * 资金链路专用店铺 ID：待审核 / 已驳回的店铺不得查余额、申请提现
     * （此前 /funds、/funds/settlements、/funds/withdrawals、/funds/withdraw 对未审核店铺也放行，
     * 与同库其余 5 处 APPROVED 校验不一致）。
     * DISABLED（被平台停业）仍允许查看与提取存量余额——停业处置不等于没收商家资金。
     */
    private Long currentFundMerchantId() {
        Long userId = UserContext.getUserId();
        com.fresh.entity.Merchant m = merchantMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.fresh.entity.Merchant>()
                        .eq(com.fresh.entity.Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new com.fresh.common.BizException("未找到店铺信息，请先完成入驻");
        }
        String st = m.getAuditStatus();
        if ("PENDING".equals(st) || "REJECTED".equals(st)) {
            throw new com.fresh.common.BizException("商家店铺尚未通过平台审核，资金功能暂不可用");
        }
        return m.getId();
    }

    /**
     * 店铺审核状态（唯一不校验审核结果的商家接口）。
     * 供商家中心在「待审核 / 已驳回」时展示入驻指引，而非让各页面连环报错。
     */
    @GetMapping("/shop/status")
    public Result<java.util.Map<String, Object>> shopStatus() {
        Long userId = UserContext.getUserId();
        com.fresh.entity.Merchant m = merchantMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.fresh.entity.Merchant>()
                        .eq(com.fresh.entity.Merchant::getUserId, userId).last("limit 1"));
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        if (m == null) {
            data.put("auditStatus", "NONE");
            data.put("shopName", null);
            data.put("auditRemark", null);
            data.put("appliedAt", null);
        } else {
            data.put("auditStatus", m.getAuditStatus());
            data.put("shopName", m.getShopName());
            data.put("auditRemark", m.getAuditRemark());
            data.put("appliedAt", m.getCreatedAt());
        }
        return Result.success(data);
    }

    /** 资金账户概览：可提现余额 / 冻结中 / 累计结算 / 累计佣金 / 累计提现 */
    @GetMapping("/funds")
    public Result<com.fresh.dto.MerchantFundVO> funds() {
        return Result.success(merchantFundService.overview(currentFundMerchantId()));
    }

    /** 结算流水（订单入账 / 退款冲回） */
    @GetMapping("/funds/settlements")
    public Result<List<com.fresh.entity.MerchantSettlement>> settlements(
            @RequestParam(defaultValue = "50") int limit) {
        return Result.success(merchantFundService.settlements(currentFundMerchantId(), limit));
    }

    /** 我的提现记录 */
    @GetMapping("/funds/withdrawals")
    public Result<List<com.fresh.entity.MerchantWithdrawal>> withdrawals() {
        return Result.success(merchantFundService.withdrawals(currentFundMerchantId()));
    }

    /** 申请提现（申请即冻结；body: { "amount": 100.00, "remark": "对公账户 xxx" }） */
    @PostMapping("/funds/withdraw")
    public Result<com.fresh.entity.MerchantWithdrawal> withdraw(
            @RequestBody java.util.Map<String, Object> body) {
        Object amount = body == null ? null : body.get("amount");
        if (amount == null) {
            throw new com.fresh.common.BizException("请填写提现金额");
        }
        BigDecimal value;
        try {
            value = new BigDecimal(String.valueOf(amount));
        } catch (NumberFormatException e) {
            throw new com.fresh.common.BizException("提现金额格式不正确");
        }
        Object remark = body.get("remark");
        return Result.success(merchantFundService.applyWithdrawal(currentFundMerchantId(), value,
                remark == null ? null : String.valueOf(remark)));
    }

    /**
     * 设置提现收款支付宝账号（body: { "account": "手机号/邮箱/2088用户ID" }，空串清除）。
     * 设置后平台审核提现时自动转账到该账户；不设置则走线下打款登记模式。
     */
    @PutMapping("/funds/withdraw-account")
    public Result<Void> updateWithdrawAccount(@RequestBody java.util.Map<String, Object> body) {
        Object account = body == null ? null : body.get("account");
        merchantFundService.updateWithdrawAccount(currentFundMerchantId(),
                account == null ? null : String.valueOf(account));
        return Result.success();
    }

    /** 履约 SLA（近 30 天按时率 / 迟到 / 在途超时 / 冷链按时率） */
    @GetMapping("/fulfillment/sla")
    public Result<SlaOverviewVO> fulfillmentSla() {
        return Result.success(fulfillmentSlaService.merchantSla(UserContext.getUserId()));
    }

    /** 单均履约成本核算（配送/冷链/包装成本模型 + SLA 真实赔付，含近 7 天趋势） */
    @GetMapping("/fulfillment/cost-summary")
    public Result<com.fresh.dto.FulfillmentCostVO> fulfillmentCost() {
        return Result.success(merchantConsoleService.fulfillmentCost(UserContext.getUserId()));
    }

    /** 商品图视觉一致性巡检（尺寸 / 比例 / 体积 / 可读性） */
    @GetMapping("/images/audit")
    public Result<ImageAuditVO> imageAudit() {
        return Result.success(imageAuditService.merchantAudit(UserContext.getUserId()));
    }

    /** 本店 SLA 超时告警列表 */
    @GetMapping("/sla-alerts")
    public Result<List<SlaAlertVO>> slaAlerts(@RequestParam(required = false) String status) {
        return Result.success(slaAlertService.merchantList(UserContext.getUserId(), status));
    }

    /** 本店待处理 SLA 告警数 */
    @GetMapping("/sla-alerts/pending-count")
    public Result<Integer> slaPendingCount() {
        return Result.success(slaAlertService.merchantPendingCount(UserContext.getUserId()));
    }

    /** 处理 SLA 告警（仅本店；越权 id 按「不存在」拒绝） */
    @PutMapping("/sla-alerts/{id}/handle")
    public Result<Void> handleSlaAlert(@PathVariable Long id) {
        slaAlertService.handleForMerchant(id, UserContext.getUserId());
        return Result.success();
    }

    /** 站内信通知列表（unreadOnly=true 仅未读） */
    @GetMapping("/notifications")
    public Result<List<NotificationVO>> notifications(
            @RequestParam(required = false) Boolean unreadOnly,
            @RequestParam(defaultValue = "20") int limit) {
        return Result.success(notificationService.list(UserContext.getUserId(), unreadOnly, limit));
    }

    /** 未读通知数 */
    @GetMapping("/notifications/unread-count")
    public Result<Integer> unreadNotificationCount() {
        return Result.success(notificationService.unreadCount(UserContext.getUserId()));
    }

    /** 标记通知已读 */
    @PutMapping("/notifications/{id}/read")
    public Result<Void> readNotification(@PathVariable Long id) {
        notificationService.markRead(id, UserContext.getUserId());
        return Result.success();
    }

    /** 销售趋势（最近 days 天） */
    @GetMapping("/sales-trend")
    public Result<SalesTrendVO> salesTrend(@RequestParam(defaultValue = "7") int days) {
        return Result.success(merchantConsoleService.salesTrend(UserContext.getUserId(), days));
    }

    /**
     * 站外投放渠道读数：链接带 ?src= 进店产生的订单，按渠道给「单数 + 实付金额」。
     * 口径与全店统计一致（已支付及以上、金额取 pay_amount），空值归 (direct) 桶。
     */
    @GetMapping("/traffic-sources")
    public Result<java.util.Map<String, Object>> trafficSources(@RequestParam(defaultValue = "30") int days) {
        return Result.success(merchantConsoleService.trafficSources(UserContext.getUserId(), days));
    }

    /** 销量预测（未来 days 天，基于历史销量 + 多模型择优） */
    @GetMapping("/sales-forecast")
    public Result<SalesForecastVO> salesForecast(
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "60") int historyDays) {
        return Result.success(salesForecastService.forecast(UserContext.getUserId(), days, historyDays));
    }

    /** 智能定价建议（按临期/库存/动销计算建议折扣） */
    @GetMapping("/pricing/suggestions")
    public Result<List<PricingSuggestionVO>> pricingSuggestions() {
        return Result.success(dynamicPricingService.suggestions(UserContext.getUserId()));
    }

    /** 采纳定价建议：写入/更新动态折扣 */
    @PostMapping("/pricing/apply")
    public Result<Void> applyPricing(@RequestParam Long productId, @RequestParam BigDecimal rate) {
        dynamicPricingService.apply(UserContext.getUserId(), productId, rate);
        return Result.success();
    }

    /** 撤销动态折扣 */
    @PostMapping("/pricing/revert")
    public Result<Void> revertPricing(@RequestParam Long productId) {
        dynamicPricingService.revert(UserContext.getUserId(), productId);
        return Result.success();
    }

    // ==================== 评价管理（商家回复） ====================

    /** 本店商品的评价分页（可按评分 / 是否已回复筛选） */
    @GetMapping("/reviews")
    public Result<Page<ReviewAdminVO>> reviews(
            @RequestParam(required = false) Integer rating,
            @RequestParam(required = false) Integer hasReply,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(merchantConsoleService.pageReviews(
                UserContext.getUserId(), rating, hasReply, page, size));
    }

    /** 回复评价（已回复则覆盖更新，仅限本店商品） */
    @PostMapping("/reviews/{id}/reply")
    public Result<Void> replyReview(@PathVariable Long id, @RequestBody @Valid ReplyForm form) {
        merchantConsoleService.replyReview(UserContext.getUserId(), id, form.getContent());
        return Result.success();
    }

    /** 回复表单 */
    @Data
    public static class ReplyForm {
        @NotBlank(message = "请填写回复内容")
        private String content;
    }
}
