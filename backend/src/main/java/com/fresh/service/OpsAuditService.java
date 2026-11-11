package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.entity.OpsAuditLog;

/**
 * 平台操作审计：统一记录危险操作的「操作人 / 时间 / 前后值 / 来源 / 原因」。
 *
 * <p>失败策略由实现决定：普通场景写失败只记错误日志；资金类 / PII 类场景在
 * {@code security.audit.strict=true}（默认）下会抛出异常让业务失败。</p>
 */
public interface OpsAuditService {

    void record(String scene, String target, Long operatorId,
                Object before, Object after, String reason);

    void record(String scene, String target, Long operatorId,
                Object before, Object after, String reason, String detail);

    Page<OpsAuditLog> page(long page, long size, String scene);
}
