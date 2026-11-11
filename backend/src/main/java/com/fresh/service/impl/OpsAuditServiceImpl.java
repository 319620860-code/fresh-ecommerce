package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fresh.entity.OpsAuditLog;
import com.fresh.entity.User;
import com.fresh.mapper.OpsAuditLogMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.OpsAuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 平台操作审计实现：只追加，不做修改/删除。
 *
 * <p><b>失败策略</b>：普通场景审计写失败只记错误日志（不阻断业务）；PII 与资金类场景
 * （明细分发、提现、退款、发票、支付、结算等）默认<b>向上抛出</b>让业务失败——
 * 这类操作一旦发生却没有审计痕迹，事后无法追责也无法对账，宁可失败也不留缺口。
 * 严格模式可用 {@code security.audit.strict=false} 关闭（仅建议在本地演示/联调时使用）。</p>
 *
 * <p><b>写权限隔离</b>（部署侧执行，不在代码内）：{@code ops_audit_log} 只给应用账号
 * {@code INSERT + SELECT}，不授予 {@code UPDATE / DELETE / DROP}；查询与导出走独立的只读账号；
 * DDL 只允许 DBA 账号执行。这样即使应用被注入或服务被攻陷，也只能追加伪造记录，
 * 无法抹掉或改写既有审计行；进一步可对该表开启 binlog 归档或外部只读投递做防篡改留证。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpsAuditServiceImpl implements OpsAuditService {

    /** 审计写失败必须让业务失败的场景前缀：资金类 + PII 类 */
    private static final String[] STRICT_SCENE_PREFIXES = {
            "WITHDRAW", "INVOICE", "REFUND", "PAYMENT", "SETTLE", "FUND",
            "ADMIN_ORDER_RECEIVER_REVEAL", "RECEIVER_REVEAL", "USER_STATUS_CHANGE",
            "MERCHANT_AUDIT", "COMPENSATE"
    };

    private final OpsAuditLogMapper opsAuditLogMapper;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;

    /** 严格模式：PII/资金类场景审计失败时抛出，让业务回滚/失败；默认开启 */
    @org.springframework.beans.factory.annotation.Value("${security.audit.strict:true}")
    private boolean strictAudit;

    @Override
    public void record(String scene, String target, Long operatorId,
                       Object before, Object after, String reason) {
        record(scene, target, operatorId, before, after, reason, null);
    }

    @Override
    public void record(String scene, String target, Long operatorId,
                       Object before, Object after, String reason, String detail) {
        try {
            OpsAuditLog row = new OpsAuditLog();
            row.setScene(scene);
            row.setTarget(target);
            row.setBeforeValue(json(before));
            row.setAfterValue(json(after));
            row.setDetail(detail);
            row.setReason(reason);
            row.setOperatorId(operatorId);
            row.setOperatorName(operatorName(operatorId));
            row.setCreatedAt(LocalDateTime.now().withNano(0));
            opsAuditLogMapper.insert(row);
        } catch (Exception e) {
            if (strictAudit && isStrictScene(scene)) {
                // PII / 资金类：没有审计痕迹就不允许留下业务结果，向上抛出由事务回滚
                log.error("关键操作审计写入失败，已中止业务 scene={} target={} operatorId={}",
                        scene, target, operatorId, e);
                throw new com.fresh.common.BizException("关键操作审计写入失败，本次操作已中止，请联系管理员");
            }
            // 其余场景审计失败不能阻断业务，但必须留错误日志便于排查
            log.error("写入操作审计失败 scene={} target={} operatorId={}", scene, target, operatorId, e);
        }
    }

    private static boolean isStrictScene(String scene) {
        if (scene == null) {
            return false;
        }
        String s = scene.trim().toUpperCase(java.util.Locale.ROOT);
        for (String prefix : STRICT_SCENE_PREFIXES) {
            if (s.startsWith(prefix) || s.contains(prefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Page<OpsAuditLog> page(long page, long size, String scene) {
        long safePage = Math.max(1, page);
        long safeSize = Math.min(100, Math.max(1, size));
        LambdaQueryWrapper<OpsAuditLog> qw = new LambdaQueryWrapper<OpsAuditLog>()
                .eq(scene != null && !scene.isBlank(), OpsAuditLog::getScene, scene)
                .orderByDesc(OpsAuditLog::getCreatedAt)
                .orderByDesc(OpsAuditLog::getId);
        return opsAuditLogMapper.selectPage(new Page<>(safePage, safeSize), qw);
    }

    private String json(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private String operatorName(Long operatorId) {
        if (operatorId == null) {
            return "系统";
        }
        User user = userMapper.selectById(operatorId);
        if (user == null) {
            return "user#" + operatorId;
        }
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername() == null ? "user#" + operatorId : user.getUsername();
    }
}
