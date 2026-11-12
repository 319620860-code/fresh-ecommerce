package com.fresh.service;

import com.fresh.dto.PaymentVO;

import java.util.Map;

/**
 * 支付服务（支付宝为真实渠道，微信/云闪付为演示渠道；缺省渠道落演示渠道，避免漏参建出真实扣款单）。
 */
public interface PaymentService {

    /** 为订单创建支付单（已存在待支付单则复用），返回支付单 + 模拟二维码链接 */
    PaymentVO create(Long userId, Long orderId);

    /** 指定渠道创建支付单：ALIPAY 返回网页支付表单 HTML；微信未配置时返回模拟二维码链接 */
    PaymentVO create(Long userId, Long orderId, String channel);

    /**
     * 指定渠道创建支付单。
     *
     * @param clientIp 付款用户真实 IP（微信 H5 支付 scene_info 必填；缺省由网关使用回环地址）
     */
    PaymentVO create(Long userId, Long orderId, String channel, String clientIp);

    /**
     * 为「订单组」创建一笔支付单（跨店合单支付）：out_trade_no = 组号，
     * 支付成功/失败均按组确认（组级 CAS + 子单全成功才入账）。
     */
    PaymentVO createForGroup(Long userId, String groupNo, String channel);

    /** 组支付单（带客户端 IP，微信 H5 scene_info 必填） */
    PaymentVO createForGroup(Long userId, String groupNo, String channel, String clientIp);

    /** 模拟支付确认（演示链路：置支付成功、订单已支付、扣减库存销量） */
    PaymentVO confirmMock(Long userId, String payNo);

    /** 查询支付单状态 */
    PaymentVO getByPayNo(Long userId, String payNo);

    /**
     * 支付宝待支付单对账：逐笔查网关，已支付则走确认入账（幂等），未支付保持待支付。
     * 线上收不到异步通知时，这是「钱已扣但没回跳」的唯一兜底通道。
     *
     * @return {enabled, checked, settled} —— 本轮查询笔数与入账笔数
     */
    Map<String, Object> reconcilePendingAlipay();

    /**
     * 微信待支付单对账：逐笔向微信查单，已支付则走确认入账（幂等）。
     *
     * @return {enabled, checked, settled}
     */
    Map<String, Object> reconcilePendingWechat();
}
