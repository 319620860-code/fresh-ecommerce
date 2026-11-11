package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.AdminCouponForm;
import com.fresh.dto.AdminCouponGrantForm;
import com.fresh.dto.AdminCouponStatusForm;
import com.fresh.dto.CouponGrantResultVO;
import com.fresh.dto.CouponStatsVO;
import com.fresh.dto.CouponTemplateDeleteVO;
import com.fresh.dto.CouponTemplateVO;
import com.fresh.dto.ImageAuditNotifyForm;
import com.fresh.dto.ImageAuditVO;
import com.fresh.dto.MerchantAuditVO;
import com.fresh.dto.PlatformAnalyticsVO;
import com.fresh.dto.PlatformOverviewVO;
import com.fresh.dto.SlaAlertVO;
import com.fresh.dto.SlaOverviewVO;
import com.fresh.dto.UserAdminVO;
import com.fresh.service.AdminConsoleService;
import com.fresh.service.ColdChainService;
import com.fresh.service.CouponService;
import com.fresh.service.FulfillmentSlaService;
import com.fresh.service.ImageAuditService;
import com.fresh.service.SlaAlertService;
import com.fresh.task.AutoReceiveTask;
import com.fresh.task.RefundAuditTimeoutTask;
import com.fresh.task.SupplierQualificationTask;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台管理端接口。整个模块需登录且角色为 ADMIN（由 @RequireRole + RoleInterceptor 统一校验）。
 */
@RestController
@RequestMapping("/api/admin")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问该模块")
public class AdminConsoleController {

    @Autowired
    private AdminConsoleService adminConsoleService;

    @Autowired
    private com.fresh.service.StoreDataQualityService storeDataQualityService;

    @Autowired
    private com.fresh.service.OpsAuditService opsAuditService;

    /** 商家提现打款模式：线上转账需账号具备「转账到支付宝账户」产品权限（个人账号不可签约） */
    @org.springframework.beans.factory.annotation.Value("${alipay.transfer-online:false}")
    private boolean transferOnline;

    /** 提现打款模式（前端据此决定弹「支付宝转账」还是「线下打款登记流水号」） */
    @org.springframework.web.bind.annotation.GetMapping("/withdraw-mode")
    public Result<java.util.Map<String, Object>> withdrawMode() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        // 与提现审核的实际通道判定保持一致：开关打开且通道可用（配置齐全 + 证书模式）才走线上转账
        boolean online = transferOnline && alipayGatewayService.enabled() && alipayGatewayService.certMode();
        m.put("transferOnline", online);
        return Result.success(m);
    }

    @Autowired
    private com.fresh.service.AlipayGatewayService alipayGatewayService;

    @Autowired
    private FulfillmentSlaService fulfillmentSlaService;

    @Autowired
    private ImageAuditService imageAuditService;

    @Autowired
    private SlaAlertService slaAlertService;

    @Autowired
    private com.fresh.task.StockScanTask stockScanTask;

    @Autowired
    private CouponService couponService;

    @Autowired
    private com.fresh.service.MemberService memberService;

    @Autowired
    private com.fresh.service.RepurchaseReminderService repurchaseReminderService;

    /** 复购率对比（会员 vs 普通用户，近 90 天人均月均复购） */
    @GetMapping("/stats/repurchase-compare")
    public Result<com.fresh.dto.RepurchaseCompareVO> repurchaseCompare(@RequestParam(defaultValue = "90") int windowDays) {
        return Result.success(memberService.repurchaseCompare(windowDays));
    }

    /** 转化率漏斗（P1-3 访问→加购→下单，含样本量披露） */
    @GetMapping("/stats/conversion-funnel")
    public Result<com.fresh.dto.ConversionFunnelVO> conversionFunnel(@RequestParam(defaultValue = "30") int windowDays) {
        return Result.success(adminConsoleService.conversionFunnel(windowDays));
    }

    /** 推荐归因漏斗（P1-6 曝光→点击→成交，按推荐位拆分；口径与 Node 演示端一致） */
    @GetMapping("/stats/recommend-funnel")
    public Result<com.fresh.dto.RecommendFunnelVO> recommendFunnel(@RequestParam(defaultValue = "30") int days) {
        return Result.success(adminConsoleService.recommendFunnel(days));
    }

    /** 手动触发复购提醒扫描（P0-2，亦供演示/运维；定时任务每日 09:30 自动跑） */
    @PostMapping("/tasks/repurchase-reminder")
    public Result<Integer> runRepurchaseReminder() {
        return Result.success(repurchaseReminderService.scan());
    }

    /** 手动触发 SLA 超时扫描（P1-2：告警+退运费+硬超时补偿券；定时任务每 5 分钟自动跑） */
    @PostMapping("/sla/scan")
    public Result<Integer> slaScan() {
        return Result.success(slaAlertService.scan());
    }

    /**
     * 手动触发一轮库存巡检（低库存 / 临期 / 紧急临期三档）。
     * 演示与回归都不该为了看一条预警去等 5 分钟定时窗口——与冷链采样、SLA 扫描同一形态。
     */
    @PostMapping("/stock-scan/run")
    public Result<java.util.Map<String, Integer>> stockScan() {
        int[] c = stockScanTask.scanOnce();
        java.util.Map<String, Integer> out = new java.util.LinkedHashMap<>();
        out.put("lowCreated", c[0]);
        out.put("expiringCreated", c[1]);
        out.put("urgentCreated", c.length > 2 ? c[2] : 0);
        return Result.success(out);
    }

    /** 品类履约时效承诺配置（P1-2 分层：FRESH/COLD/FROZEN 小时数） */
    @GetMapping("/fulfillment/promised-config")
    public Result<java.util.Map<String, Integer>> promisedConfig() {
        return Result.success(fulfillmentSlaService.promisedConfig());
    }

    /** 优惠券模板列表（平台级会员定向发券） */
    @GetMapping("/coupons")
    public Result<java.util.List<CouponTemplateVO>> coupons() {
        return Result.success(couponService.listAllTemplates());
    }

    /** 新建优惠券模板（memberLevelId：0 全部用户 / 2 银卡及以上 / 3 金卡及以上） */
    @PostMapping("/coupons")
    public Result<Void> createCoupon(@RequestBody @jakarta.validation.Valid AdminCouponForm form) {
        couponService.createTemplate(form, UserContext.getUserId());
        return Result.success();
    }

    /** 编辑优惠券模板（券类型创建后不可修改；总量不得小于已领取数量） */
    @PutMapping("/coupons/{id}")
    public Result<Void> updateCoupon(@PathVariable Long id,
                                     @RequestBody @jakarta.validation.Valid AdminCouponForm form) {
        couponService.updateTemplate(id, form, UserContext.getUserId());
        return Result.success();
    }

    /** 券模板上下架（1-启用 0-停用；停用不影响已领取券的可用性） */
    @PostMapping("/coupons/{id}/status")
    public Result<Void> updateCouponStatus(@PathVariable Long id,
                                           @RequestBody @jakarta.validation.Valid AdminCouponStatusForm form) {
        couponService.updateTemplateStatus(id, form.getStatus(), UserContext.getUserId());
        return Result.success();
    }

    /** 失效删除：无领取记录物理删除，有领取记录转作废（未使用券置 VOID） */
    @DeleteMapping("/coupons/{id}")
    public Result<CouponTemplateDeleteVO> deleteCoupon(@PathVariable Long id) {
        return Result.success(couponService.deleteTemplate(id, UserContext.getUserId()));
    }

    /** 券核销统计：领取/使用/作废/剩余/核销率，全部由 user_coupon 实际行数派生 */
    @GetMapping("/coupons/{id}/stats")
    public Result<CouponStatsVO> couponStats(@PathVariable Long id) {
        return Result.success(couponService.templateStats(id));
    }

    /** 批量/定向发券（userIds 列表即名单；余额不足整批拒绝，单用户超限逐条报错） */
    @PostMapping("/coupons/{id}/grant")
    public Result<CouponGrantResultVO> grantCoupon(@PathVariable Long id,
                                                   @RequestBody @jakarta.validation.Valid AdminCouponGrantForm form) {
        return Result.success(couponService.grantToUsers(id, form.getUserIds(), UserContext.getUserId()));
    }

    @Autowired
    private RefundAuditTimeoutTask refundAuditTimeoutTask;

    @Autowired
    private AutoReceiveTask autoReceiveTask;

    @Autowired
    private SupplierQualificationTask supplierQualificationTask;

    @Autowired
    private com.fresh.task.PointsExpireTask pointsExpireTask;

    @Autowired
    private com.fresh.task.MemberLevelReviewTask memberLevelReviewTask;

    @Autowired
    private com.fresh.task.ExpiryWriteOffTask expiryWriteOffTask;

    @Autowired
    private com.fresh.task.OrderTimeoutTask orderTimeoutTask;

    @Autowired
    private ColdChainService coldChainService;

    /** 平台运营总览 */
    @GetMapping("/overview")
    public Result<PlatformOverviewVO> overview() {
        return Result.success(adminConsoleService.overview());
    }

    /** 全平台履约 SLA（近 30 天） */
    @GetMapping("/fulfillment/sla")
    public Result<SlaOverviewVO> fulfillmentSla() {
        return Result.success(fulfillmentSlaService.platformSla());
    }

    /** 全平台商品图视觉一致性巡检 */
    @GetMapping("/images/audit")
    public Result<ImageAuditVO> imageAudit() {
        return Result.success(imageAuditService.platformAudit());
    }

    /** 向不合规商品所属商家下发整改提醒（bizNo 幂等，重复点击不刷屏） */
    @PostMapping("/images/audit/notify")
    public Result<ImageAuditVO.NotifyResult> notifyImageAudit(
            @RequestBody(required = false) ImageAuditNotifyForm form) {
        return Result.success(imageAuditService.notifyIssues(form == null ? null : form.getProductIds()));
    }

    /** 手动触发 SLA 超时告警扫描（定时任务每 5 分钟自动执行，此接口便于演示） */
    @PostMapping("/sla-alerts/scan")
    public Result<Integer> scanSlaAlerts() {
        return Result.success(slaAlertService.scan());
    }

    /**
     * 手动触发供应商资质巡检（定时任务默认 6 小时一轮，此接口便于演示与 e2e 确定性复跑）：
     * 重算资质状态并补发「已过期 / 即将到期」站内信，返回本轮提醒的供应商家数。
     */
    @PostMapping("/supplier-qualification/scan")
    public Result<Integer> scanSupplierQualification() {
        return Result.success(supplierQualificationTask.runOnce());
    }

    /**
     * 手动触发退款审核超时处置扫描（P1-1）：催办超时未审核的商家、按策略自动同意。
     * 定时任务每 5 分钟自动执行，此接口便于演示「商家超时不处理 → 系统自动退款」。
     */
    @PostMapping("/refund-audit/scan")
    public Result<java.util.Map<String, Integer>> scanRefundAudit() {
        return Result.success(refundAuditTimeoutTask.scan());
    }

    /**
     * 手动触发自动确认收货扫描（P1-4）：已送达超过 N 天的订单自动置为已完成。
     * 定时任务每 5 分钟自动执行，此接口便于演示。
     */
    @PostMapping("/auto-receive/scan")
    public Result<Integer> scanAutoReceive() {
        return Result.success(autoReceiveTask.autoConfirm());
    }

    /**
     * 手动触发积分到期核销（P2-4）：扫描到期 EARN 流水并扣减余额、记 EXPIRE 流水。
     * 定时任务每 10 分钟自动执行，此接口便于演示「积分到期自动扣减」。
     *
     * @return 本轮核销的积分总数
     */
    @PostMapping("/points/expire-scan")
    public Result<Integer> scanPointsExpire() {
        return Result.success(pointsExpireTask.expirePoints());
    }

    /**
     * 手动触发会员等级重算（P2-4）：按成长值升降级，降级会发站内信说明。
     * 定时任务每 30 分钟自动执行，此接口便于演示「成长值下降 → 等级回落」。
     *
     * @return 本轮等级发生变化的用户数
     */
    @PostMapping("/member-level/review")
    public Result<Integer> reviewMemberLevel() {
        return Result.success(memberLevelReviewTask.reviewLevels());
    }

    /**
     * 手动触发到期批次报废（批次级库存 + FEFO）：把「已过期且仍有可用量」的批次清零并记 EXPIRE 流水。
     * 定时任务每 5 分钟自动执行，此接口便于演示「批次到期 → 自动报废」，也让回归可确定性复跑。
     *
     * @return 本轮报废的批次数
     */
    @PostMapping("/expiry-writeoff/scan")
    public Result<Integer> scanExpiryWriteOff() {
        return Result.success(expiryWriteOffTask.autoWriteOff());
    }

    /**
     * 手动触发一轮冷链 IoT 探针采样：给全部冷链商品补一条仓内采样，并给在途（已发货的冷链订单）
     * 按订单+运单绑定补采样。定时任务每 5 分钟自动执行，此接口便于演示「发货 → 在途温度链」，
     * 也让回归可确定性复跑。
     *
     * @return 本轮写入的采样条数
     */
    @PostMapping("/cold-chain/sample")
    public Result<Integer> sampleColdChain() {
        return Result.success(coldChainService.mockSample());
    }

    /**
     * 手动触发一轮「待支付超时自动取消」扫描：超过 order.timeout.minutes（默认 30 分钟）
     * 仍未支付的订单取消并回补库存/券/积分/活动名额。定时任务每 60 秒一拍，演示与回归
     * 都不能靠等窗口来断言状态流转，故提供此入口。
     *
     * @return 本轮纳入超时处理的订单数
     */
    @PostMapping("/order-timeout/scan")
    public Result<Integer> scanOrderTimeout() {
        return Result.success(orderTimeoutTask.cancelTimeout());
    }

    @Autowired
    private com.fresh.service.PaymentService paymentService;

    /**
     * 手动触发一轮支付宝待支付单对账：逐笔查网关，已支付即按确认链路入账。
     * 线上在分享码网关后收不到异步通知，这一路是「用户付款后没回跳」的兜底通道，
     * 也供回归用例确定性复跑（不必等定时窗口）。
     *
     * @return {enabled, checked, settled}
     */
    @PostMapping("/payment-reconcile/scan")
    public Result<java.util.Map<String, Object>> scanPaymentReconcile() {
        return Result.success(paymentService.reconcilePendingAlipay());
    }

    /** 全平台 SLA 超时告警列表 */
    @GetMapping("/sla-alerts")
    public Result<java.util.List<SlaAlertVO>> slaAlerts(@RequestParam(required = false) String status) {
        return Result.success(slaAlertService.platformList(status));
    }

    /**
     * 处理 SLA 告警（闭环）：URGE 责令商家限时处理 / COMPENSATE 平台主动赔付（幂等）/
     * CLOSE 关闭告警；处理说明必填，返回处理结果摘要供前端展示。
     */
    @PutMapping("/sla-alerts/{id}/handle")
    public Result<String> handleSlaAlert(@PathVariable Long id,
                                         @RequestBody java.util.Map<String, String> body) {
        return Result.success(slaAlertService.handle(id,
                body.get("action"), body.get("remark"), UserContext.getUserId()));
    }

    /** 平台运营数据分析（多表关联查询：销量排行/分类占比/商家排行/用户排行/趋势/评价统计） */
    @GetMapping("/stats/analytics")
    public Result<PlatformAnalyticsVO> analytics() {
        return Result.success(adminConsoleService.analytics());
    }

    /** 用户分页 */
    @GetMapping("/users")
    public Result<Page<UserAdminVO>> users(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(adminConsoleService.pageUsers(keyword, role, status, page, size));
    }

    /** 启用/禁用用户 */
    @PutMapping("/users/{id}/status")
    public Result<Void> setUserStatus(@PathVariable Long id, @RequestParam Integer status) {
        adminConsoleService.setUserStatus(UserContext.getUserId(), id, status);
        return Result.success();
    }

    /** 商家分页（审核） */
    @GetMapping("/merchants")
    public Result<Page<MerchantAuditVO>> merchants(
            @RequestParam(required = false) String auditStatus,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(adminConsoleService.pageMerchants(auditStatus, keyword, page, size));
    }

    /** 商家审核：approve / reject */
    /** 认证/取消商家冷链资质（平台维护，商家侧只读） */
    @PutMapping("/merchants/{id}/cold-chain")
    public Result<Void> merchantColdChain(@PathVariable Long id, @RequestParam Integer certified) {
        adminConsoleService.setMerchantColdChain(UserContext.getUserId(), id, certified);
        return Result.success();
    }

    @PutMapping("/merchants/{id}/audit")
    public Result<Void> audit(@PathVariable Long id,
                              @RequestParam String action,
                              @RequestParam(required = false) String remark) {
        adminConsoleService.auditMerchant(UserContext.getUserId(), id, action, remark);
        return Result.success();
    }

    /**
     * 门店主数据质量校验（审核弹窗前展示）：同步跑一次规则，返回阻断项与检查记录。
     * 经纬度疑似互换会在这里被自动对调并回写。
     */
    @GetMapping("/merchants/{id}/quality")
    public Result<java.util.Map<String, Object>> merchantQuality(@PathVariable Long id) {
        com.fresh.algorithm.StoreDataQualityRules.Outcome outcome = storeDataQualityService.checkMerchant(id);
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("merchantId", id);
        data.put("coordStatus", outcome.coordStatus());
        data.put("coordCorrected", outcome.coordCorrected());
        data.put("latitude", outcome.latitude());
        data.put("longitude", outcome.longitude());
        data.put("blocking", outcome.hasBlocking());
        data.put("blockingText", outcome.blockingText());
        data.put("checks", storeDataQualityService.openChecks(id));
        return Result.success(data);
    }

    /** 手动触发门店主数据巡检（每日任务同样全量跑一遍） */
    @PostMapping("/store-data-quality/scan")
    public Result<java.util.Map<String, Integer>> scanStoreDataQuality() {
        return Result.success(storeDataQualityService.checkAll());
    }

    // ==================== 资金与发票（P3-2 / P3-3） ====================

    @Autowired
    private com.fresh.service.MerchantFundService merchantFundService;

    @Autowired
    private com.fresh.service.InvoiceService invoiceService;

    /** 提现申请列表（status 可空：APPLIED/PROCESSING/PAID/FAILED/REJECTED） */
    @GetMapping("/withdrawals")
    public Result<java.util.List<com.fresh.entity.MerchantWithdrawal>> withdrawals(
            @RequestParam(required = false) String status) {
        return Result.success(merchantFundService.listWithdrawals(status));
    }

    /** 提现审核：approve=true 打款/发起转账，false 驳回（解冻退回余额）；审核人取自登录态 */
    @PostMapping("/withdrawals/{id}/audit")
    public Result<Void> auditWithdrawal(@PathVariable Long id,
                                        @RequestBody(required = false) java.util.Map<String, Object> body) {
        boolean approve = body != null && Boolean.parseBoolean(String.valueOf(body.get("approve")));
        Object remark = body == null ? null : body.get("remark");
        Object serial = body == null ? null : body.get("bankSerialNo");
        Object receipt = body == null ? null : body.get("receiptUrl");
        String remarkText = remark == null ? null : String.valueOf(remark);
        merchantFundService.auditWithdrawal(id, approve, remarkText,
                serial == null ? null : String.valueOf(serial),
                receipt == null ? null : String.valueOf(receipt),
                UserContext.getUserId());
        // 资金类操作必须留痕：strict 模式下审计写失败会让本次请求失败（见 OpsAuditServiceImpl）
        java.util.Map<String, Object> after = new java.util.LinkedHashMap<>();
        after.put("withdrawalId", id);
        after.put("approve", approve);
        after.put("bankSerialNo", serial == null ? null : String.valueOf(serial));
        after.put("receiptUrl", receipt == null ? null : String.valueOf(receipt));
        opsAuditService.record("WITHDRAW_AUDIT", "withdrawal#" + id, UserContext.getUserId(),
                null, after, approve ? "平台审核通过并打款" : "平台审核驳回", remarkText);
        return Result.success();
    }

    /** 提现单：主动查询支付宝转账结果（受理中单会即时确认并落库） */
    @GetMapping("/withdrawals/{id}/transfer-status")
    public Result<com.fresh.entity.MerchantWithdrawal> withdrawalTransferStatus(@PathVariable Long id) {
        return Result.success(merchantFundService.queryWithdrawalTransfer(id));
    }

    /** 发票列表（status 可空：APPLIED/ISSUED/CANCELLED） */
    @GetMapping("/invoices")
    public Result<java.util.List<com.fresh.entity.Invoice>> invoices(
            @RequestParam(required = false) String status) {
        return Result.success(invoiceService.listAll(status));
    }

    /** 开票（生成发票号，APPLIED → ISSUED） */
    @PostMapping("/invoices/{id}/issue")
    public Result<com.fresh.entity.Invoice> issueInvoice(@PathVariable Long id) {
        com.fresh.entity.Invoice invoice = invoiceService.issue(id);
        java.util.Map<String, Object> after = new java.util.LinkedHashMap<>();
        after.put("invoiceId", id);
        after.put("invoiceNo", invoice == null ? null : invoice.getInvoiceNo());
        after.put("orderNo", invoice == null ? null : invoice.getOrderNo());
        after.put("amount", invoice == null || invoice.getAmount() == null ? null : invoice.getAmount().toPlainString());
        after.put("status", invoice == null ? null : invoice.getStatus());
        opsAuditService.record("INVOICE_ISSUE", "invoice#" + id, UserContext.getUserId(),
                null, after, "平台开具发票");
        return Result.success(invoice);
    }

    /** 红冲（ISSUED → CANCELLED） */
    @PostMapping("/invoices/{id}/cancel")
    public Result<Void> cancelInvoice(@PathVariable Long id,
                                      @RequestBody(required = false) java.util.Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        invoiceService.cancel(id, reason);
        java.util.Map<String, Object> after = new java.util.LinkedHashMap<>();
        after.put("invoiceId", id);
        after.put("status", "CANCELLED");
        opsAuditService.record("INVOICE_CANCEL", "invoice#" + id, UserContext.getUserId(),
                null, after, "平台红冲作废发票", reason);
        return Result.success();
    }
}
