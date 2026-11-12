package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PaymentVO;
import com.fresh.service.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 支付接口（需登录；支付宝为真实通道，微信/云闪付为标注清楚的演示通道）。
 */
@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    @Autowired
    private PaymentService paymentService;
    @Autowired
    private com.fresh.service.AlipayGatewayService alipayGatewayService;
    @Autowired
    private com.fresh.service.WechatPayGatewayService wechatPayGatewayService;

    /** 创建支付单：ALIPAY 返回网页支付表单 HTML；演示渠道返回模拟二维码 */
    @PostMapping("/create")
    public Result<PaymentVO> create(@RequestBody @Valid CreatePayForm form, jakarta.servlet.http.HttpServletRequest request) {
        return Result.success(paymentService.create(currentUserId(), form.getOrderId(),
                form.getChannel(), com.fresh.common.ClientIpResolver.resolve(request)));
    }

    /** 创建组支付单（跨店合单）：out_trade_no = 组号，成功/失败均按整组确认 */
    @PostMapping("/group/create")
    public Result<PaymentVO> createGroup(@RequestBody @Valid CreateGroupPayForm form,
                                         jakarta.servlet.http.HttpServletRequest request) {
        return Result.success(paymentService.createForGroup(currentUserId(), form.getGroupNo(),
                form.getChannel(), com.fresh.common.ClientIpResolver.resolve(request)));
    }

    /** 模拟支付成功确认（演示用：置成功、订单已支付、扣库存） */
    @PostMapping("/{payNo}/confirm")
    public Result<PaymentVO> confirm(@PathVariable String payNo) {
        return Result.success(paymentService.confirmMock(currentUserId(), payNo));
    }

    /** 查询支付单状态 */
    @GetMapping("/{payNo}")
    public Result<PaymentVO> get(@PathVariable String payNo) {
        return Result.success(paymentService.getByPayNo(currentUserId(), payNo));
    }

    /**
     * 支付方式偏好：落在 user 表（payment_channel / payment_auto_pay），重启与多实例都保持。
     * 微信 / 云闪付为明确标注的演示通道；支付宝为真实生产通道（配置齐全时），列表里排第一。
     */
    @Autowired
    private com.fresh.mapper.UserMapper userMapper;

    private List<Map<String, Object>> buildChannels() {
        boolean alipayEnabled = alipayGatewayService.enabled();
        boolean wechatEnabled = wechatPayGatewayService.enabled();
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(channel("ALIPAY", "支付宝", alipayEnabled
                ? "支付宝网页支付（AI 网页应用收款）"
                : "需配置支付宝应用 APPID / 私钥 / 支付宝公钥", alipayEnabled, !alipayEnabled));
        list.add(channel("WECHAT", wechatEnabled ? "微信支付" : "微信支付（演示）", wechatEnabled
                ? "微信 Native 扫码支付（APIv3，已配置商户凭证）"
                : "演示通道：配置 WECHATPAY_* 后自动切换真实扫码，当前不发起真实扣款", true, !wechatEnabled));
        list.add(channel("WECHAT_H5", wechatEnabled ? "微信 H5 支付" : "微信 H5（演示）", wechatEnabled
                ? "移动浏览器拉起微信支付（需在商户平台配置 H5 支付域名）"
                : "演示通道：配置 WECHATPAY_* 后自动切换真实 H5，当前不发起真实扣款", true, !wechatEnabled));
        list.add(channel("UNIONPAY", "云闪付（演示）", "演示通道：不发起真实扣款，仅用于流程展示", true, true));
        return list;
    }

    private static Map<String, Object> channel(String code, String name, String desc,
                                               boolean enabled, boolean demo) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("desc", desc);
        m.put("enabled", enabled);
        m.put("demo", demo);
        return m;
    }

    /** 支付方式列表 + 当前用户的偏好 */
    @GetMapping("/channels")
    public Result<Map<String, Object>> channels() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("channels", buildChannels());
        data.put("preference", prefOf(currentUserId()));
        return Result.success(data);
    }

    /** 当前偏好：默认取第一个可用渠道 + 不免密 */
    @GetMapping("/preference")
    public Result<Map<String, Object>> preference() {
        return Result.success(prefOf(currentUserId()));
    }

    /** 更新偏好：只能选择已开通渠道 */
    @PostMapping("/preference")
    public Result<Map<String, Object>> updatePreference(@RequestBody @Valid PreferenceForm form) {
        Long userId = currentUserId();
        boolean enabled = buildChannels().stream()
                .anyMatch(c -> form.getChannel().equals(c.get("code")) && Boolean.TRUE.equals(c.get("enabled")));
        if (!enabled) {
            throw new BizException("该支付方式未开通，请选择已开通的渠道");
        }
        userMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.fresh.entity.User>()
                .eq(com.fresh.entity.User::getId, userId)
                .set(com.fresh.entity.User::getPaymentChannel, form.getChannel())
                .set(com.fresh.entity.User::getPaymentAutoPay, Boolean.TRUE.equals(form.getAutoPay()) ? 1 : 0));
        Map<String, Object> pref = new LinkedHashMap<>();
        pref.put("channel", form.getChannel());
        pref.put("autoPay", Boolean.TRUE.equals(form.getAutoPay()));
        return Result.success(pref);
    }

    private Map<String, Object> prefOf(Long userId) {
        Map<String, Object> pref = new LinkedHashMap<>();
        com.fresh.entity.User user = userId == null ? null : userMapper.selectById(userId);
        String storedChannel = user == null ? null : user.getPaymentChannel();
        boolean storedEnabled = storedChannel != null && buildChannels().stream()
                .anyMatch(c -> storedChannel.equals(c.get("code")) && Boolean.TRUE.equals(c.get("enabled")));
        // 默认取第一个已开通渠道（此前固定取第一位，支付宝未配置时会默认到不可用通道）
        String defaultChannel = buildChannels().stream()
                .filter(c -> Boolean.TRUE.equals(c.get("enabled")))
                .map(c -> String.valueOf(c.get("code")))
                .findFirst().orElse("WECHAT");
        pref.put("channel", storedEnabled ? storedChannel : defaultChannel);
        pref.put("autoPay", user != null && Integer.valueOf(1).equals(user.getPaymentAutoPay()));
        return pref;
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    @Data
    public static class CreatePayForm {
        @NotNull(message = "订单不能为空")
        private Long orderId;
        /** 可选：ALIPAY / WECHAT / UNIONPAY；缺省为 WECHAT（演示渠道，避免漏参直接建出真实扣款单） */
        private String channel;
    }

    @Data
    public static class CreateGroupPayForm {
        @NotBlank(message = "账单不能为空")
        private String groupNo;
        private String channel;
    }

    @Data
    public static class PreferenceForm {
        @NotBlank(message = "请选择支付方式")
        private String channel;
        private Boolean autoPay;
    }
}
