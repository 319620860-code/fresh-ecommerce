package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.CreateOrderForm;
import com.fresh.dto.DeliveryEligibilityVO;
import com.fresh.dto.DispatchMapVO;
import com.fresh.dto.GroupCancelVO;
import com.fresh.dto.LogisticsTraceVO;
import com.fresh.dto.OrderGroupVO;
import com.fresh.dto.OrderVO;
import com.fresh.entity.Address;
import com.fresh.entity.TemperatureRecord;
import com.fresh.mapper.AddressMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.DeliveryEligibilityService;
import com.fresh.service.LogisticsService;
import com.fresh.service.OrderService;
import com.fresh.service.RefundProgressService;
import com.fresh.service.StorageReminderService;
import com.fresh.service.StorageAdviceService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 订单接口（需登录）。
 */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    @Autowired
    private OrderService orderService;

    @Autowired
    private LogisticsService logisticsService;

    @Autowired
    private ColdChainService coldChainService;

    @Autowired
    private StorageAdviceService storageAdviceService;

    @Autowired
    private RefundProgressService refundProgressService;

    @Autowired
    private StorageReminderService storageReminderService;

    @Autowired
    private AddressMapper addressMapper;

    @Autowired
    private DeliveryEligibilityService deliveryEligibilityService;

    /**
     * 配送资格预检（P0-2）：结算页提交订单前预判「半小时达 / 标准配送」及不可达原因。
     * merchantId + lat/lng 为约定参数；city/district 参与配送区域与冷链覆盖判定，
     * 也可改传 addressId 直接读取收货地址档案（会校验地址归属）。
     */
    @GetMapping("/eligibility")
    public Result<DeliveryEligibilityVO> eligibility(
            @RequestParam Long merchantId,
            @RequestParam(required = false) Long addressId,
            @RequestParam(required = false) BigDecimal lat,
            @RequestParam(required = false) BigDecimal lng,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String district,
            @RequestParam(defaultValue = "false") boolean coldChain) {
        Address address;
        if (addressId != null) {
            address = addressMapper.selectById(addressId);
            if (address == null || !currentUserId().equals(address.getUserId())) {
                throw new BizException("收货地址不存在");
            }
        } else {
            address = new Address();
            address.setLatitude(lat);
            address.setLongitude(lng);
            address.setCity(city);
            address.setDistrict(district);
        }
        return Result.success(deliveryEligibilityService.evaluate(merchantId, address, coldChain));
    }

    /**
     * 创建订单：
     * - 购物车结算：{ addressId, cartItemIds: [1,2], remark }
     * - 直接购买：{ addressId, productId, quantity, remark }
     */
    @PostMapping
    public Result<OrderGroupVO> create(@RequestBody @Valid CreateOrderForm form) {
        return Result.success(orderService.create(currentUserId(), form));
    }

    /** 我的订单分页（orderNo：通知定位用精确过滤） */
    @GetMapping
    public Result<Page<OrderVO>> page(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(orderService.pageByUser(currentUserId(), status, orderNo, page, size));
    }

    /**
     * 组账单详情（跨店合单）：组号 + 全部店铺子单 + 组合计与总实付，仅账单本人可见。
     * 单店铺订单也可查（组内只有一张子单），前端按 merchantCount 决定是否展示分组区域。
     */
    @GetMapping("/group/{groupNo}")
    public Result<OrderGroupVO> groupDetail(@PathVariable String groupNo) {
        return Result.success(orderService.groupDetail(currentUserId(), groupNo));
    }

    /** 订单详情 */
    @GetMapping("/{orderNo}")
    public Result<OrderVO> detail(@PathVariable String orderNo) {
        return Result.success(orderService.detailByOrderNo(currentUserId(), orderNo));
    }

    /** 保鲜与食用建议：按商品保质期/温层排出「先吃顺序」（只读，订单本人） */
    @GetMapping("/{orderNo}/storage-advice")
    public Result<Map<String, Object>> storageAdvice(@PathVariable String orderNo) {
        return Result.success(storageAdviceService.adviceForUser(currentUserId(), orderNo));
    }

    /** 保鲜提醒（订单本人，幂等）：把先吃建议 + 菜谱推荐推送为站内信 */
    @PostMapping("/{orderNo}/storage-reminder")
    public Result<Map<String, Object>> storageReminder(@PathVariable String orderNo) {
        return Result.success(storageReminderService.remind(currentUserId(), orderNo));
    }

    /** 退款进度时间线（订单本人）：申请 → 商家审核 → 退款到账（+ 平台介入） */
    @GetMapping("/{orderNo}/refund/progress")
    public Result<Map<String, Object>> refundProgress(@PathVariable String orderNo) {
        return Result.success(refundProgressService.progressForUser(currentUserId(), orderNo));
    }

    /**
     * 配送地图数据（论文 4.4 可视化）：门店坐标 + 配送半径圈、收货地址、骑手位置。
     * 仅限订单本人；坐标缺失的项为 null，前端按需隐藏地图。
     */
    @GetMapping("/{orderNo}/dispatch-map")
    public Result<DispatchMapVO> dispatchMap(@PathVariable String orderNo) {
        return Result.success(orderService.dispatchMap(currentUserId(), orderNo));
    }

    /**
     * 取消整单（跨店合单待支付）：组内全部子单一次性取消，资产回补一次，组置 CLOSED。
     * 已支付账单不在此处理（按店铺走退款流程）。
     *
     * <p>重复取消仍是业务码 200（保持首次取消的返回约定），但 data.alreadyClosed=true
     * 且 message 给出「该账单已取消」文案，前端据此提示；资产不会回补第二次。</p>
     */
    @PostMapping("/group/{groupNo}/cancel")
    public Result<GroupCancelVO> cancelGroup(@PathVariable String groupNo,
                                             @RequestParam(required = false) String reason) {
        return Result.success(orderService.cancelGroup(currentUserId(), groupNo, reason));
    }

    /** 取消订单（仅待支付；合单子单会被拒绝，需取消整单） */
    @PostMapping("/{orderNo}/cancel")
    public Result<Void> cancel(@PathVariable String orderNo, @RequestParam(required = false) String reason) {
        orderService.cancel(currentUserId(), orderNo, reason);
        return Result.success();
    }

    /** 确认收货 */
    @PostMapping("/{orderNo}/receive")
    public Result<Void> receive(@PathVariable String orderNo) {
        orderService.receive(currentUserId(), orderNo);
        return Result.success();
    }

    /**
     * 申请退款（仅 PAID/SHIPPED/DELIVERED，被驳回后可再次申请）。
     * body: { "reason": "商品不新鲜" }
     */
    @PostMapping("/{orderNo}/refund/apply")
    public Result<Void> applyRefund(@PathVariable String orderNo,
                                    @RequestBody(required = false) java.util.Map<String, Object> body) {
        String reason = body == null || body.get("reason") == null
                ? null : String.valueOf(body.get("reason"));
        // P3-1：lines 非空即「按行部分退款」；为空走整单全额
        java.util.List<com.fresh.dto.RefundLine> lines = new java.util.ArrayList<>();
        Object raw = body == null ? null : body.get("lines");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof java.util.Map<?, ?> m)) {
                    continue;
                }
                com.fresh.dto.RefundLine line = new com.fresh.dto.RefundLine();
                Object itemId = m.get("orderItemId");
                Object qty = m.get("quantity");
                line.setOrderItemId(itemId == null ? null : Long.valueOf(String.valueOf(itemId)));
                line.setQuantity(qty == null ? null : Integer.valueOf(String.valueOf(qty)));
                lines.add(line);
            }
        }
        orderService.applyRefund(currentUserId(), orderNo, reason, lines.isEmpty() ? null : lines);
        return Result.success();
    }

    /** 物流轨迹查询 */
    @GetMapping("/{orderNo}/traces")
    public Result<List<LogisticsTraceVO>> traces(@PathVariable String orderNo) {
        OrderVO order = orderService.detailByOrderNo(currentUserId(), orderNo);
        return Result.success(logisticsService.listByOrderId(order.getId()));
    }

    /** 冷链全程温度（订单维度）：发货后按订单/运单绑定的探针记录，仅订单本人可查 */
    @GetMapping("/{orderNo}/cold-chain")
    public Result<List<TemperatureRecord>> coldChain(@PathVariable String orderNo) {
        OrderVO order = orderService.detailByOrderNo(currentUserId(), orderNo);
        return Result.success(coldChainService.recentByOrder(order.getId(), 50));
    }

    /** 发货（商家/管理员） */
    @PostMapping("/{orderNo}/ship")
    public Result<Void> ship(@PathVariable String orderNo) {
        logisticsService.ship(orderNo, currentUserId(), UserContext.getRole());
        return Result.success();
    }

    /** 模拟配送推进一步（商家/管理员，演示用：立即补下一个轨迹节点） */
    @PostMapping("/{orderNo}/simulate-delivery")
    public Result<Void> simulateDelivery(@PathVariable String orderNo) {
        logisticsService.simulateNext(orderNo, currentUserId(), UserContext.getRole());
        return Result.success();
    }

    /** 开始拣货（商家/管理员）：写入「拣货中」轨迹 */
    @PostMapping("/{orderNo}/picking")
    public Result<Void> startPicking(@PathVariable String orderNo) {
        logisticsService.startPicking(orderNo, currentUserId(), UserContext.getRole());
        return Result.success();
    }

    /** 拣货完成（商家/管理员）：写入「已打包」轨迹 */
    @PostMapping("/{orderNo}/picking-done")
    public Result<Void> pickingDone(@PathVariable String orderNo) {
        logisticsService.pickingDone(orderNo, currentUserId(), UserContext.getRole());
        return Result.success();
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }
}
