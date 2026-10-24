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
}
