package com.fresh.service;

import com.fresh.dto.PaymentVO;

/**
 * 支付服务（支付宝为真实渠道，微信/云闪付为演示渠道；缺省渠道落演示渠道，避免漏参建出真实扣款单）。
 */
public interface PaymentService {

    /** 为订单创建支付单（已存在待支付单则复用），返回支付单 + 模拟二维码链接 */
    PaymentVO create(Long userId, Long orderId);

    /** 指定渠道创建支付单：ALIPAY 返回网页支付表单 HTML；演示渠道返回模拟二维码链接 */
    PaymentVO create(Long userId, Long orderId, String channel);

    /** 模拟支付确认（演示链路：置支付成功、订单已支付、扣减库存销量） */
    PaymentVO confirmMock(Long userId, String payNo);

    /** 查询支付单状态 */
    PaymentVO getByPayNo(Long userId, String payNo);
}
