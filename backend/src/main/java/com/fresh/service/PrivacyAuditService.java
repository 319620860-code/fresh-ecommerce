package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.PrivacyAuditLogVO;

import java.util.Map;

/**
 * 隐私明文查看：所有明文还原动作必须留痕，并提供审计分页查询。
 */
public interface PrivacyAuditService {

    /**
     * 查看明文（RISK_EVENT 风控主体 / ORDER 收货信息），成功后写一条审计。
     *
     * @param scene      RISK_EVENT / ORDER
     * @param id         风控事件 id 或订单号
     * @param reason     查看原因（必填）
     * @param operatorId 当前管理员 user.id
     */
    Map<String, Object> unmask(String scene, String id, String reason, Long operatorId);

    /** 审计日志分页（时间倒序） */
    Page<PrivacyAuditLogVO> page(long page, long size);
}
