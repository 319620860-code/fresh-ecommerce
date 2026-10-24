package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.MerchantAuditVO;
import com.fresh.dto.PlatformOverviewVO;
import com.fresh.dto.UserAdminVO;

/**
 * 平台管理端服务：用户管理、商家审核、平台运营总览。
 * 仅 ADMIN 角色可调用（由 Controller 校验）。
 */
public interface AdminConsoleService {

    /** 用户分页（可按关键词/角色/状态过滤） */
    Page<UserAdminVO> pageUsers(String keyword, String role, Integer status, long page, long size);

    /** 启用/禁用用户（禁止禁用自己与其他管理员，避免锁死平台） */
    void setUserStatus(Long operatorId, Long userId, Integer status);

    /** 商家分页（可按审核状态/关键词过滤） */
    Page<MerchantAuditVO> pageMerchants(String auditStatus, String keyword, long page, long size);

    /** 商家审核：approve / reject */
    void auditMerchant(Long merchantId, String action, String remark);

    /** 平台运营总览 */
    PlatformOverviewVO overview();

    /** 平台运营数据分析（多表关联查询：销量排行/分类占比/商家排行/用户排行/趋势/评价统计） */
    com.fresh.dto.PlatformAnalyticsVO analytics();
}
