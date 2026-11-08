package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.dto.CapacityActionForm;
import com.fresh.dto.CapacityAssignForm;
import com.fresh.dto.CapacityRiskOrderVO;
import com.fresh.service.DeliveryCapacityRiskService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台管理端：运力风险清单与运营处置。
 *
 * <ul>
 *   <li>GET  /risks：分页筛出风险订单，供运营主动干预；</li>
 *   <li>GET  /riders：本店可补派骑手与负载；</li>
 *   <li>POST /risks/{orderNo}/assign-rider：补派骑手（承诺时间不变）；</li>
 *   <li>POST /risks/{orderNo}/contact-merchant：站内信联系商家并留痕；</li>
 *   <li>POST /risks/{orderNo}/handle：标记已处理并移出清单；</li>
 *   <li>POST /refresh：手动复核（清处置留痕后按最新运力重判）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/delivery-capacity")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看运力风险")
public class AdminDeliveryCapacityController {

    @Autowired
    private DeliveryCapacityRiskService deliveryCapacityRiskService;

    @GetMapping("/risks")
    public Result<Page<CapacityRiskOrderVO>> risks(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.success(deliveryCapacityRiskService.pageRisks(merchantId, page, size));
    }

    @GetMapping("/riders")
    public Result<Map<String, Object>> riders(@RequestParam(required = false) Long merchantId) {
        return Result.success(deliveryCapacityRiskService.riders(merchantId));
    }

    @PostMapping("/risks/{orderNo}/assign-rider")
    public Result<Map<String, Object>> assignRider(@PathVariable String orderNo,
                                                   @RequestBody(required = false) CapacityAssignForm form) {
        Long riderId = form == null ? null : form.getRiderId();
        boolean force = form != null && Boolean.TRUE.equals(form.getForce());
        return Result.success(deliveryCapacityRiskService.assignRider(orderNo, riderId, force));
    }

    @PostMapping("/risks/{orderNo}/contact-merchant")
    public Result<Map<String, Object>> contactMerchant(@PathVariable String orderNo,
                                                       @RequestBody(required = false) CapacityActionForm form) {
        return Result.success(deliveryCapacityRiskService.contactMerchant(
                orderNo, form == null ? null : form.getNote()));
    }

    @PostMapping("/risks/{orderNo}/handle")
    public Result<Map<String, Object>> handle(@PathVariable String orderNo,
                                              @RequestBody(required = false) CapacityActionForm form) {
        return Result.success(deliveryCapacityRiskService.handleRisk(
                orderNo, form == null ? null : form.getRemark()));
    }

    @PostMapping("/refresh")
    public Result<Map<String, Object>> refresh(@RequestParam(required = false) Long merchantId) {
        DeliveryCapacityRiskService.RefreshOutcome outcome = deliveryCapacityRiskService.refresh(merchantId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("flagged", outcome.flagged());
        out.put("rechecked", outcome.rechecked());
        out.put("checkedAt", outcome.checkedAt());
        out.put("scope", merchantId == null ? "ALL" : "MERCHANT:" + merchantId);
        out.put("message", "复核完成，当前 " + outcome.flagged() + " 单承诺半小时达但无可派运力");
        return Result.success(out);
    }
}
