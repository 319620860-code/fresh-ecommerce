package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.PrivacyAuditLogVO;
import com.fresh.entity.Order;
import com.fresh.entity.PrivacyAuditLog;
import com.fresh.entity.RiskEvent;
import com.fresh.entity.User;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PrivacyAuditLogMapper;
import com.fresh.mapper.RiskEventMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.PrivacyAuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 隐私明文查看实现：查明文与写审计在同一事务内完成，避免「看了但没留痕」。
 */
@Service
public class PrivacyAuditServiceImpl implements PrivacyAuditService {

    private static final int REASON_MAX = 200;

    @Autowired
    private RiskEventMapper riskEventMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private PrivacyAuditLogMapper privacyAuditLogMapper;
    @Autowired
    private UserMapper userMapper;

    @Override
    @Transactional
    public Map<String, Object> unmask(String scene, String id, String reason, Long operatorId) {
        String sceneCode = scene == null ? "" : scene.trim().toUpperCase();
        String target = id == null ? "" : id.trim();
        if (target.isEmpty()) {
            throw new BizException("请指定要查看的记录");
        }
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) {
            throw new BizException("请填写查看原因");
        }
        if (why.length() > REASON_MAX) {
            why = why.substring(0, REASON_MAX);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        String targetKey;
        if ("RISK_EVENT".equals(sceneCode)) {
            RiskEvent event = riskEventMapper.selectById(parseId(target));
            if (event == null) {
                throw new BizException("风控事件不存在");
            }
            targetKey = "riskEvent#" + event.getId();
            out.put("subjectType", event.getSubjectType());
            out.put("subjectId", event.getSubjectId());
            out.put("ruleCode", event.getRuleCode());
            out.put("decision", event.getDecision());
            out.put("evidence", event.getEvidence());
        } else if ("ORDER".equals(sceneCode)) {
            Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                    .eq(Order::getOrderNo, target).last("limit 1"));
            if (order == null) {
                throw new BizException("订单不存在");
            }
            targetKey = "order#" + order.getOrderNo();
            out.put("orderNo", order.getOrderNo());
            out.put("receiverName", order.getReceiverName());
            out.put("receiverPhone", order.getReceiverPhone());
            out.put("receiverAddress", order.getReceiverAddress());
        } else {
            throw new BizException("不支持的明文场景");
        }

        String operatorName = operatorName(operatorId);
        LocalDateTime now = LocalDateTime.now().withNano(0);
        PrivacyAuditLog log = new PrivacyAuditLog();
        log.setScene(sceneCode);
        log.setTarget(targetKey);
        log.setReason(why);
        log.setOperatorId(operatorId);
        log.setOperatorName(operatorName);
        log.setCreatedAt(now);
        privacyAuditLogMapper.insert(log);

        out.put("auditId", log.getId());
        out.put("operatorName", operatorName);
        out.put("createdAt", now);
        return out;
    }

    @Override
    public Page<PrivacyAuditLogVO> page(long page, long size) {
        long safePage = Math.max(1, page);
        long safeSize = Math.min(100, Math.max(1, size));
        Page<PrivacyAuditLog> raw = privacyAuditLogMapper.selectPage(new Page<>(safePage, safeSize),
                new LambdaQueryWrapper<PrivacyAuditLog>()
                        .orderByDesc(PrivacyAuditLog::getCreatedAt)
                        .orderByDesc(PrivacyAuditLog::getId));
        Page<PrivacyAuditLogVO> result = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        List<PrivacyAuditLogVO> rows = raw.getRecords().stream().map(item -> {
            PrivacyAuditLogVO vo = new PrivacyAuditLogVO();
            vo.setId(item.getId());
            vo.setScene(item.getScene());
            vo.setTarget(item.getTarget());
            vo.setReason(item.getReason());
            vo.setOperatorId(item.getOperatorId());
            vo.setOperatorName(item.getOperatorName());
            vo.setCreatedAt(item.getCreatedAt());
            return vo;
        }).toList();
        result.setRecords(rows);
        return result;
    }

    private Long parseId(String raw) {
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException e) {
            throw new BizException("风控事件不存在");
        }
    }

    private String operatorName(Long operatorId) {
        if (operatorId == null) {
            return "平台管理员";
        }
        User user = userMapper.selectById(operatorId);
        if (user == null) {
            return "平台管理员";
        }
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername() == null ? "平台管理员" : user.getUsername();
    }
}
