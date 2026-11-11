package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.common.DeviceTokenUtils;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.LogisticsTraceVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.TemperatureRecord;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.LogisticsService;
import com.fresh.service.impl.ColdChainServiceImpl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 设备上报通道：骑手端 H5 与车载温控探针。
 *
 * <p>这类终端没有账号体系，凭「订单级 HMAC 令牌」放行（{@link DeviceTokenUtils}）：
 * 令牌由商家在订单页获取后转交，只能推进/记录它自己那一单，越权与伪造都会被拒。</p>
 *
 * <p>与演示镜像 web-preview 的 /api/delivery/*、/api/cold-chain/report、
 * /api/merchant/orders/:orderNo/report-link 三个端点同口径。</p>
 */
@RestController
public class DeliveryReportController {

    private static final String SCOPE = "delivery-report";
    private static final List<String> FLOW_STANDARD =
            List.of("运输中", "已到达配送站", "派送中", "已签收");
    private static final List<String> FLOW_HALF_HOUR = List.of("配送中", "已送达");

    @Autowired
    private DeviceTokenUtils tokens;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private LogisticsService logisticsService;
    @Autowired
    private ColdChainService coldChainService;

    @Value("${delivery.report.address-mask:true}")
    private boolean addressMask;

    private Order mustOrder(String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        return order;
    }

    /**
     * 商家/平台获取该单的骑手上报链接（令牌在有效期内可重复获取，重新获取即续期）。
     *
     * <p>链接只带「订单号 + 订单级令牌」，<b>不再携带全站分享码</b>：历史实现为了过分享网关，
     * 把 {@code site.share-code}（或从 alipay.return-url 解析出的同一份）原样拼进 path 返回给
     * 任意商家——商家拿自己的订单就能顺手拿到全站分享码，等于把站点准入凭证当订单附属品外泄。
     * 站点级准入应由部署侧（反代/网关）按订单或商家维度签发，不能由业务接口回吐。</p>
     */
    @GetMapping("/api/merchant/orders/{orderNo}/report-link")
    public Result<Map<String, Object>> reportLink(@PathVariable String orderNo) {
        Long uid = UserContext.getUserId();
        Order order = mustOrder(orderNo);
        Merchant m = merchantMapper.selectById(order.getMerchantId());
        boolean owner = m != null && uid != null && uid.equals(m.getUserId());
        if (!owner && !"ADMIN".equals(UserContext.getRole())) {
            throw new BizException("无权获取该订单的上报链接");
        }
        String token = tokens.token(SCOPE, orderNo);
        String qs = "orderNo=" + URLEncoder.encode(orderNo, StandardCharsets.UTF_8) + "&token=" + token;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderNo", orderNo);
        out.put("token", token);
        out.put("tokenExpiresInSeconds", tokens.expiresInSeconds());
        out.put("path", "/delivery-report?" + qs);
        return Result.success(out);
    }

    /** 骑手端首屏：本单要走的节点、已完成到哪一步、送到哪里 */
    @GetMapping("/api/delivery/{orderNo}/report-info")
    public Result<Map<String, Object>> info(@PathVariable String orderNo,
                                            @RequestParam(required = false) String token) {
        Order order = mustOrder(orderNo);
        if (!tokens.verify(SCOPE, orderNo, token)) {
            throw new BizException("上报令牌无效或已过期");
        }
        Merchant m = merchantMapper.selectById(order.getMerchantId());
        List<String> flow = "HALF_HOUR".equals(order.getDeliveryMode()) ? FLOW_HALF_HOUR : FLOW_STANDARD;
        List<String> done = new ArrayList<>();
        for (LogisticsTraceVO t : logisticsService.listByOrderId(order.getId())) {
            if (t.getNode() != null) {
                done.add(t.getNode());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderNo", order.getOrderNo());
        out.put("shopName", m == null ? "" : m.getShopName());
        out.put("riderName", order.getRiderName());
        out.put("status", order.getStatus());
        String rn = order.getReceiverName() == null ? "" : order.getReceiverName();
        out.put("receiverName", rn.isEmpty() ? "" : rn.charAt(0) + "**");
        // 骑手只需「送到哪条街/哪栋」即可履约，门牌与单元号属于非必需 PII：
        // 默认脱敏（保留文字部分、数字打码），需要完整门牌的场景由 delivery.report.address-mask=false 显式放开。
        out.put("addressText", addressMask ? maskAddress(order.getReceiverAddress()) : order.getReceiverAddress());
        out.put("expectedArrivalTime", order.getExpectedArrivalTime() == null ? null : order.getExpectedArrivalTime().toString().replace('T', ' '));
        out.put("flow", flow);
        out.put("done", done);
        return Result.success(out);
    }

    /** 地址脱敏：保留省市区/街道等文字描述，门牌、单元、房号等数字一律打码 */
    private static String maskAddress(String address) {
        if (address == null || address.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(address.length());
        for (int i = 0; i < address.length(); i++) {
            char c = address.charAt(i);
            sb.append(Character.isDigit(c) ? '*' : c);
        }
        return sb.toString();
    }

    /** 骑手上报一个配送节点；event=DELIVERED 时一路推到终态（已送达/已签收） */
    @PostMapping("/api/delivery/{orderNo}/report")
    public Result<Map<String, Object>> report(@PathVariable String orderNo,
                                              @RequestBody(required = false) Map<String, Object> body) {
        Order order = mustOrder(orderNo);
        String token = body == null ? null : String.valueOf(body.getOrDefault("token", ""));
        if (!tokens.verify(SCOPE, orderNo, token)) {
            throw new BizException("上报令牌无效或已过期");
        }
        if (!"SHIPPED".equals(order.getStatus())) {
            throw new BizException("订单未在配送中，无法上报");
        }
        boolean toLast = body != null && "DELIVERED".equals(String.valueOf(body.get("event")));
        Merchant m = merchantMapper.selectById(order.getMerchantId());
        if (m == null || m.getUserId() == null) {
            throw new BizException("订单所属商家不存在");
        }
        String node = null;
        // 以商家身份复用同一套配送状态机，避免长出第二套「骑手专用」流转
        for (int i = 0; i < 4; i++) {
            List<String> before = new ArrayList<>();
            for (LogisticsTraceVO t : logisticsService.listByOrderId(order.getId())) {
                before.add(t.getNode());
            }
            logisticsService.simulateNext(orderNo, m.getUserId(), "MERCHANT");
            List<String> after = new ArrayList<>();
            for (LogisticsTraceVO t : logisticsService.listByOrderId(order.getId())) {
                after.add(t.getNode());
            }
            after.removeAll(before);
            if (after.isEmpty()) {
                break;
            }
            node = after.get(after.size() - 1);
            if (!toLast) {
                break;
            }
            if ("DELIVERED".equals(orderMapper.selectById(order.getId()).getStatus())) {
                break;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("node", node);
        out.put("terminal", node != null && ("已签收".equals(node) || "已送达".equals(node)));
        out.put("source", "RIDER");
        return Result.success(out);
    }

    /** 车载探针/骑手端温度上报：来源 REPORT，超温同样触发温控拦截 */
    @PostMapping("/api/cold-chain/report")
    public Result<Map<String, Object>> coldReport(@RequestBody(required = false) Map<String, Object> body) {
        String orderNo = body == null ? "" : String.valueOf(body.getOrDefault("orderNo", ""));
        Order order = mustOrder(orderNo);
        String token = String.valueOf(body.getOrDefault("token", ""));
        if (!tokens.verify(SCOPE, orderNo, token)) {
            throw new BizException("上报令牌无效");
        }
        Object tempRaw = body.get("temp");
        BigDecimal temp;
        try {
            temp = new BigDecimal(String.valueOf(tempRaw));
        } catch (Exception e) {
            throw new BizException("温度值格式不正确");
        }
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId()));
        Long coldProductId = null;
        for (OrderItem item : items) {
            Product p = productMapper.selectById(item.getProductId());
            if (p != null && Integer.valueOf(1).equals(p.getColdChainRequired())) {
                coldProductId = p.getId();
                break;
            }
        }
        if (coldProductId == null) {
            throw new BizException("该订单没有需要温控上报的冷链商品");
        }
        String waybill = order.getWaybillNo();
        if (waybill == null || waybill.isEmpty()) {
            waybill = "CC" + orderNo;
        }
        TemperatureRecord rec = coldChainService.report(order.getId(), coldProductId, temp, waybill);
        // ZONE_BOUNDS 是 Map.of() 建的不可变表，查 null 键会直接 NPE
        String zone = rec.getZone();
        double[] bounds = zone == null ? ColdChainServiceImpl.ZONE_BOUNDS.get("NORMAL")
                : ColdChainServiceImpl.ZONE_BOUNDS.getOrDefault(zone,
                        ColdChainServiceImpl.ZONE_BOUNDS.get("NORMAL"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", coldProductId);
        out.put("temp", rec.getTemp());
        out.put("allowedRange", List.of(num(bounds[0]), num(bounds[1])));
        out.put("status", rec.getStatus());
        out.put("message", "WARN".equals(rec.getStatus())
                ? "超温已记录（合规 " + num(bounds[0]) + "~" + num(bounds[1]) + "℃），该单温控拦截按同一规则生效"
                : "温度合规，已作为真实上报点入库");
        return Result.success(out);
    }

    /** 整数不带小数点，与镜像 `${range[0]}~${range[1]}` 的读数口径一致 */
    private static Object num(double d) {
        return d == Math.rint(d) ? (Object) (long) d : (Object) d;
    }
}
