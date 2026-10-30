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
 * 支付接口（需登录；MOCK 模拟渠道演示完整支付链路）。
 */
@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    @Autowired
    private PaymentService paymentService;

    /** 创建支付单（返回模拟二维码链接 codeUrl） */
    @PostMapping("/create")
    public Result<PaymentVO> create(@RequestBody @Valid CreatePayForm form) {
        return Result.success(paymentService.create(currentUserId(), form.getOrderId()));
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
     * 支付方式偏好（演示口径）：偏好存进程内存、重启重置，不新增数据表。
     * 只有 MOCK 通道真实可用，其余渠道如实标记为「演示环境未开通」。
     */
    private static final ConcurrentHashMap<Long, Map<String, Object>> PREFS = new ConcurrentHashMap<>();

    private static final List<Map<String, Object>> CHANNELS = buildChannels();

    private static List<Map<String, Object>> buildChannels() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(channel("MOCK", "演示支付", "本地模拟通道：下单后直接确认支付", true));
        list.add(channel("WECHAT", "微信支付", "需商户号与支付证书，演示环境未开通", false));
        list.add(channel("ALIPAY", "支付宝", "需应用签约，演示环境未开通", false));
        list.add(channel("UNIONPAY", "云闪付", "需银联商户资质，演示环境未开通", false));
        return list;
    }

    private static Map<String, Object> channel(String code, String name, String desc, boolean enabled) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("desc", desc);
        m.put("enabled", enabled);
        return m;
    }

    /** 支付方式列表 + 当前用户的偏好 */
    @GetMapping("/channels")
    public Result<Map<String, Object>> channels() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("channels", CHANNELS);
        data.put("preference", prefOf(currentUserId()));
        return Result.success(data);
    }

    /** 当前偏好：默认 MOCK + 不免密 */
    @GetMapping("/preference")
    public Result<Map<String, Object>> preference() {
        return Result.success(prefOf(currentUserId()));
    }

    /** 更新偏好：只能选择已开通渠道 */
    @PostMapping("/preference")
    public Result<Map<String, Object>> updatePreference(@RequestBody @Valid PreferenceForm form) {
        Long userId = currentUserId();
        boolean enabled = CHANNELS.stream()
                .anyMatch(c -> form.getChannel().equals(c.get("code")) && Boolean.TRUE.equals(c.get("enabled")));
        if (!enabled) {
            throw new BizException("该支付方式未开通，请选择已开通的渠道");
        }
        Map<String, Object> pref = new LinkedHashMap<>();
        pref.put("channel", form.getChannel());
        pref.put("autoPay", Boolean.TRUE.equals(form.getAutoPay()));
        PREFS.put(userId, pref);
        return Result.success(pref);
    }

    private static Map<String, Object> prefOf(Long userId) {
        Map<String, Object> stored = PREFS.get(userId);
        if (stored != null) {
            return stored;
        }
        Map<String, Object> pref = new LinkedHashMap<>();
        pref.put("channel", "MOCK");
        pref.put("autoPay", false);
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
    }

    @Data
    public static class PreferenceForm {
        @NotBlank(message = "请选择支付方式")
        private String channel;
        private Boolean autoPay;
    }
}
