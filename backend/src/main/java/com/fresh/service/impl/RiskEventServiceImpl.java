package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.RiskEventGroupVO;
import com.fresh.dto.RiskEventStatsVO;
import com.fresh.entity.RiskEvent;
import com.fresh.entity.User;
import com.fresh.mapper.RiskEventMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.RiskEventService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 风控事件服务实现。
 */
@Service
public class RiskEventServiceImpl implements RiskEventService {

    private static final int MAX_SUBJECT_LEN = 64;
    private static final int MAX_EVIDENCE_LEN = 500;

    @Autowired
    private RiskEventMapper riskEventMapper;

    @Autowired
    private UserMapper userMapper;

    /** 为列表补全复核人展示名，避免前端只拿到 reviewed_by 数字 */
    private void fillReviewerNames(List<RiskEvent> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        for (RiskEvent row : rows) {
            if (row.getReviewedBy() == null) {
                continue;
            }
            User user = userMapper.selectById(row.getReviewedBy());
            if (user != null) {
                row.setReviewedByName(user.getNickname() != null && !user.getNickname().isBlank()
                        ? user.getNickname() : user.getUsername());
            }
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordReject(String scene, String subjectType, String subjectId, String ruleCode, String evidence) {
        persist(scene, subjectType, subjectId, ruleCode, evidence, "REJECT");
    }

    /**
     * 拦截留痕加入调用方事务；调用方无事务时自建一个（单连接）。
     *
     * <p>售罄审计在业务事务提交/回滚之后调用，只占一条连接；
     * 与 {@link #recordReject} 的独立事务语义不同，不会在并发下产生双连接。</p>
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void recordRejectRequired(String scene, String subjectType, String subjectId,
                                     String ruleCode, String evidence) {
        persist(scene, subjectType, subjectId, ruleCode, evidence, "REJECT");
    }

    /**
     * 放行留痕加入调用方事务，复用同一条数据库连接。
     *
     * <p>PASS 若像 REJECT 一样开 REQUIRES_NEW，高并发秒杀时每个请求会同时占用两条连接，
     * 连接池被外层事务占满后会互相等待第二个连接并超时。PASS 随订单一起提交/回滚，
     * 语义是「只有成功的订单才计入放行次数」，也更正确。</p>
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void recordPass(String scene, String subjectType, String subjectId, String ruleCode, String evidence) {
        persist(scene, subjectType, subjectId, ruleCode, evidence, "PASS");
    }

    @Override
    public long countToday(String scene, String subjectType, String subjectId) {
        Long count = riskEventMapper.selectCount(new LambdaQueryWrapper<RiskEvent>()
                .eq(RiskEvent::getScene, scene)
                .eq(RiskEvent::getSubjectType, subjectType)
                .eq(RiskEvent::getSubjectId, subjectId)
                .ge(RiskEvent::getCreatedAt, LocalDate.now().atStartOfDay()));
        return count == null ? 0L : count;
    }

    @Override
    public Page<RiskEvent> page(String scene, String subjectType, String subjectId,
                                String ruleCode, String decision, Integer days, long page, long size) {
        LambdaQueryWrapper<RiskEvent> qw = new LambdaQueryWrapper<>();
        if (hasText(scene)) {
            qw.eq(RiskEvent::getScene, scene.trim());
        }
        if (hasText(subjectType)) {
            qw.eq(RiskEvent::getSubjectType, subjectType.trim());
        }
        if (hasText(subjectId)) {
            qw.eq(RiskEvent::getSubjectId, subjectId.trim());
        }
        if (hasText(ruleCode)) {
            qw.eq(RiskEvent::getRuleCode, ruleCode.trim());
        }
        if (hasText(decision)) {
            qw.eq(RiskEvent::getDecision, decision.trim());
        }
        if (days != null && days > 0) {
            qw.ge(RiskEvent::getCreatedAt, LocalDateTime.now().minusDays(days));
        }
        qw.orderByDesc(RiskEvent::getId);
        long safePage = Math.max(1, page);
        long safeSize = Math.min(200, Math.max(1, size));
        Page<RiskEvent> result = riskEventMapper.selectPage(new Page<>(safePage, safeSize), qw);
        fillReviewerNames(result.getRecords());
        return result;
    }

    @Override
    public RiskEventStatsVO stats(int days, String scene) {
        int window = days <= 0 ? 7 : Math.min(days, 90);
        LocalDateTime from = LocalDateTime.now().minusDays(window);
        String sceneFilter = hasText(scene) ? scene.trim() : null;

        List<RiskEventGroupVO> byScene = groupBy("scene", from, sceneFilter);
        List<RiskEventGroupVO> byRule = groupBy("rule_code", from, sceneFilter);
        List<RiskEventGroupVO> byDecision = groupBy("decision", from, sceneFilter);

        RiskEventStatsVO vo = new RiskEventStatsVO();
        vo.setByScene(byScene);
        vo.setByRule(byRule);
        vo.setByDecision(byDecision);
        long total = 0;
        long pass = 0;
        long reject = 0;
        long review = 0;
        for (RiskEventGroupVO g : byDecision) {
            total += g.getCount();
            if ("PASS".equals(g.getKey())) {
                pass = g.getCount();
            } else if ("REJECT".equals(g.getKey())) {
                reject = g.getCount();
            } else if ("REVIEW".equals(g.getKey())) {
                review = g.getCount();
            }
        }
        vo.setTotal(total);
        vo.setPassCount(pass);
        vo.setRejectCount(reject);
        vo.setReviewCount(review);

        LambdaQueryWrapper<RiskEvent> pendingQw = new LambdaQueryWrapper<RiskEvent>()
                .eq(RiskEvent::getDecision, "REVIEW")
                .and(w -> w.isNull(RiskEvent::getReviewed).or().eq(RiskEvent::getReviewed, false))
                .ge(RiskEvent::getCreatedAt, from);
        if (sceneFilter != null) {
            pendingQw.eq(RiskEvent::getScene, sceneFilter);
        }
        Long pending = riskEventMapper.selectCount(pendingQw);

        LambdaQueryWrapper<RiskEvent> reviewedQw = new LambdaQueryWrapper<RiskEvent>()
                .eq(RiskEvent::getReviewed, true)
                .ge(RiskEvent::getCreatedAt, from);
        if (sceneFilter != null) {
            reviewedQw.eq(RiskEvent::getScene, sceneFilter);
        }
        Long reviewed = riskEventMapper.selectCount(reviewedQw);

        vo.setPendingReviewCount(pending == null ? 0L : pending);
        vo.setReviewedCount(reviewed == null ? 0L : reviewed);
        return vo;
    }

    @Override
    @Transactional
    public RiskEvent review(Long id, String conclusion, Long reviewerId) {
        if (id == null) {
            throw new BizException("风控事件 id 不能为空");
        }
        RiskEvent event = riskEventMapper.selectById(id);
        if (event == null) {
            throw new BizException("风控事件不存在");
        }
        if (!"REVIEW".equals(event.getDecision())) {
            throw new BizException("仅待复核（REVIEW）事件可复核");
        }
        if (Boolean.TRUE.equals(event.getReviewed())) {
            // 幂等：重复复核直接返回既有结果，不重复改统计
            return event;
        }
        String text = hasText(conclusion) ? conclusion.trim() : "";
        if (text.length() < 2) {
            throw new BizException("请填写至少 2 个字的复核结论");
        }
        if (text.length() > 200) {
            text = text.substring(0, 200);
        }
        LocalDateTime now = LocalDateTime.now();
        int rows = riskEventMapper.update(null, new LambdaUpdateWrapper<RiskEvent>()
                .eq(RiskEvent::getId, id)
                .and(w -> w.isNull(RiskEvent::getReviewed).or().eq(RiskEvent::getReviewed, false))
                .set(RiskEvent::getReviewed, true)
                .set(RiskEvent::getReviewedBy, reviewerId)
                .set(RiskEvent::getReviewedAt, now)
                .set(RiskEvent::getReviewConclusion, text));
        if (rows == 0) {
            // 并发复核：以库中已有结果为准
            RiskEvent latest = riskEventMapper.selectById(id);
            return latest == null ? event : latest;
        }
        event.setReviewed(true);
        event.setReviewedBy(reviewerId);
        event.setReviewedAt(now);
        event.setReviewConclusion(text);
        fillReviewerNames(java.util.Collections.singletonList(event));
        return event;
    }

    private void persist(String scene, String subjectType, String subjectId,
                         String ruleCode, String evidence, String decision) {
        RiskEvent event = new RiskEvent();
        event.setScene(truncate(scene, 24));
        event.setSubjectType(truncate(subjectType, 12));
        event.setSubjectId(truncate(subjectId, MAX_SUBJECT_LEN));
        event.setRuleCode(truncate(ruleCode, 40));
        event.setEvidence(truncate(evidence, MAX_EVIDENCE_LEN));
        event.setDecision(decision);
        event.setCreatedAt(LocalDateTime.now());
        riskEventMapper.insert(event);
    }

    /** 分组计数（列名仅由本类常量传入，不接受外部输入） */
    private List<RiskEventGroupVO> groupBy(String column, LocalDateTime from, String scene) {
        QueryWrapper<RiskEvent> qw = new QueryWrapper<>();
        qw.select(column + " AS grp", "COUNT(*) AS cnt");
        if (scene != null) {
            qw.eq("scene", scene);
        }
        qw.ge("created_at", from);
        qw.groupBy(column);
        qw.orderByDesc("cnt");
        return riskEventMapper.selectMaps(qw).stream().map(row -> {
            RiskEventGroupVO g = new RiskEventGroupVO();
            Object key = row.get("grp");
            g.setKey(key == null ? null : String.valueOf(key));
            Object cnt = row.get("cnt");
            g.setCount(cnt instanceof Number n ? n.longValue() : 0L);
            return g;
        }).toList();
    }

    private boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
