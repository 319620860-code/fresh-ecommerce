package com.fresh.service;

import com.fresh.dto.CouponTemplateVO;
import com.fresh.dto.UserCouponVO;

import java.util.List;

/**
 * 优惠券服务：模板展示、领取（含防刷）、券包、核销。
 */
public interface CouponService {

    /** 可领取的优惠券模板列表（含当前用户领取情况） */
    List<CouponTemplateVO> listClaimable(Long userId);

    /** 领取优惠券（防刷：限领张数 + 频控） */
    void claim(Long userId, Long templateId);

    /** 领取优惠券（带设备指纹）：新人券校验「首单前 + 同设备限领一次」 */
    void claim(Long userId, Long templateId, String deviceId);

    /** 我的券包（可按状态过滤；status 为空返回全部） */
    List<UserCouponVO> myCoupons(Long userId, String status);

    /** 核销优惠券（CAS：仅 UNUSED → USED 成功才算核销，防重复用券） */
    void markUsed(Long userCouponId, String orderNo);

    /** 取消订单时退回该订单占用的券（按订单号幂等） */
    void releaseByOrderNo(String orderNo);

    /** 平台端：全部券模板（含会员定向字段，创建时间倒序） */
    List<CouponTemplateVO> listAllTemplates();

    /** 平台端：新建券模板（支持会员等级定向，memberLevelId 0/2/3） */
    void createTemplate(com.fresh.dto.AdminCouponForm form);

    /**
     * 平台主动补偿发券（P1-2 SLA 硬超时）：绕过频控/限领/库存/等级校验（补偿不是营销），
     * 幂等：同一订单只发一次（couponCode = SLA-{orderId}-{templateId}）。
     * 返回 1=本次发放 0=已发过跳过；模板缺失返回 -1（运维信号，不抛异常阻断告警主流程）。
     */
    int grantCompensation(Long userId, Long orderId);

    /**
     * 同 {@link #grantCompensation(Long, Long)}，但允许区分赔付场景，各场景独立幂等。
     * 免运费单软超时（scene="FREEFREIGHT"，券码 SLAFF-）与硬超时追加补偿（scene 默认，券码 SLA-）
     * 必须能并存：共用一个码会让先发的一档把后发的一档永久挡死。
     */
    int grantCompensation(Long userId, Long orderId, String scene);

    /**
     * 冷启动：注册即自动发放全部可用新人券（templateCode 以 NEW 开头、启用中且在领券窗口内）。
     * 幂等：领取走常规 claim 校验（每人限领），已领过/限领满/库存空的模板静默跳过，
     * 任何失败都不影响注册主流程。返回本次实际发放张数。
     */
    int grantNewbieCoupons(Long userId);
}
