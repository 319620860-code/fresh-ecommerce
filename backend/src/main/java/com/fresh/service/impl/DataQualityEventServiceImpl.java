package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.ScheduleZone;
import com.fresh.dto.DataQualityEventStatsVO;
import com.fresh.dto.DataQualityEventVO;
import com.fresh.entity.DataQualityEvent;
import com.fresh.entity.User;
import com.fresh.mapper.DataQualityEventMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.DataQualityEventService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 数据质量事件中心实现：写入幂等、查询统计、处理闭环。
 */
@Service
public class DataQualityEventServiceImpl implements DataQualityEventService {

    private static final Set<String> DOMAINS = Set.of(
            "STORE", "PRODUCT", "ORDER", "PRICE", "STOCK", "DELIVERY", "COMPETITOR");

    private static final Set<String> SEVERITIES = Set.of("BLOCK", "WARN", "INFO");

    private static final int DETAIL_MAX = 500;

    private static final int BIZ_KEY_MAX = 80;

    @Autowired
    private DataQualityEventMapper eventMapper;

    @Autowired
    private UserMapper userMapper;

    @Override
    public boolean record(String domain, String ruleCode, String severity, String bizKey, String detail) {
        String d = normalizeUpper(domain);
        String rule = normalizeUpper(ruleCode);
        String sev = normalizeUpper(severity);
        if (!DOMAINS.contains(d)) {
            throw new BizException("未知的数据质量领域：" + domain);
        }
        if (rule.isEmpty()) {
            throw new BizException("规则码不能为空");
        }
        if (!SEVERITIES.contains(sev)) {
            throw new BizException("未知的严重级别：" + severity);
        }
        String key = bizKey == null ? "" : bizKey.trim();
        if (key.isEmpty()) {
            throw new BizException("业务键不能为空");
        }
        if (key.length() > BIZ_KEY_MAX) {
            throw new BizException("业务键超过 " + BIZ_KEY_MAX + " 字符：" + key);
        }

        String text = truncate(detail);
        LocalDate day = ScheduleZone.today();
        DataQualityEvent event = new DataQualityEvent();
        event.setDomain(d);
        event.setRuleCode(rule);
        event.setSeverity(sev);
        event.setBizKey(key);
        event.setDetail(text);
        event.setStatus("OPEN");
        event.setEventDay(day);
        event.setCreatedAt(ScheduleZone.now());
        try {
            eventMapper.insert(event);
            return true;
        } catch (DuplicateKeyException alreadyToday) {
            // 同日同规则同业务键只落一条：不重复插入；仍 OPEN 的刷新详情，已处理的保持处理结果
            eventMapper.update(null, new LambdaUpdateWrapper<DataQualityEvent>()
                    .eq(DataQualityEvent::getRuleCode, rule)
                    .eq(DataQualityEvent::getBizKey, key)
                    .eq(DataQualityEvent::getEventDay, day)
                    .eq(DataQualityEvent::getStatus, "OPEN")
                    .set(DataQualityEvent::getSeverity, sev)
                    .set(DataQualityEvent::getDetail, text));
            return false;
        }
    }

    @Override
    public Page<DataQualityEventVO> list(String domain, String ruleCode, String severity, String status,
                                         String keyword, Integer days, LocalDate from, LocalDate to,
                                         int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        LambdaQueryWrapper<DataQualityEvent> wrapper = new LambdaQueryWrapper<>();
        if (hasText(domain)) {
            wrapper.eq(DataQualityEvent::getDomain, domain.trim().toUpperCase());
        }
        if (hasText(ruleCode)) {
            wrapper.eq(DataQualityEvent::getRuleCode, ruleCode.trim().toUpperCase());
        }
        if (hasText(severity)) {
            wrapper.eq(DataQualityEvent::getSeverity, severity.trim().toUpperCase());
        }
        if (hasText(status)) {
            wrapper.eq(DataQualityEvent::getStatus, status.trim().toUpperCase());
        }
        if (hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(DataQualityEvent::getBizKey, kw)
                    .or().like(DataQualityEvent::getDetail, kw));
        }
        // 时间范围：显式 from/to 优先；只给 days 时按“近 N 天（含今天）”换算
        if (from != null) {
            wrapper.ge(DataQualityEvent::getCreatedAt, from.atStartOfDay());
        } else if (days != null && days > 0) {
            int window = Math.min(days, 90);
            wrapper.ge(DataQualityEvent::getCreatedAt,
                    LocalDate.now().minusDays(window - 1L).atStartOfDay());
        }
        if (to != null) {
            wrapper.lt(DataQualityEvent::getCreatedAt, to.plusDays(1).atStartOfDay());
        }
        wrapper.orderByDesc(DataQualityEvent::getCreatedAt)
                .orderByDesc(DataQualityEvent::getId);
        Page<DataQualityEvent> raw = eventMapper.selectPage(new Page<>(safePage, safeSize), wrapper);

        Map<Long, String> operatorNames = operatorNames(raw.getRecords());
        Page<DataQualityEventVO> result = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        result.setRecords(raw.getRecords().stream()
                .map(e -> toVO(e, e.getHandledBy() == null ? null : operatorNames.get(e.getHandledBy())))
                .toList());
        return result;
    }

    @Override
    public DataQualityEventStatsVO stats() {
        // 一次分组查询取回「domain × severity × status」的计数，再在内存聚合，避免多次扫表
        QueryWrapper<DataQualityEvent> wrapper = new QueryWrapper<>();
        wrapper.select("domain", "severity", "status", "COUNT(*) AS cnt")
                .groupBy("domain", "severity", "status");
        List<Map<String, Object>> rows = eventMapper.selectMaps(wrapper);

        DataQualityEventStatsVO vo = new DataQualityEventStatsVO();
        Map<String, DataQualityEventStatsVO.DomainStat> domainMap = new java.util.LinkedHashMap<>();
        long total = 0;
        long open = 0;
        long blockOpen = 0;
        long warnOpen = 0;
        for (Map<String, Object> row : rows) {
            String domain = Objects.toString(row.get("domain"), "");
            String severity = Objects.toString(row.get("severity"), "");
            String status = Objects.toString(row.get("status"), "");
            long count = row.get("cnt") == null ? 0 : ((Number) row.get("cnt")).longValue();
            total += count;
            boolean isOpen = "OPEN".equals(status);
            if (isOpen) {
                open += count;
                if ("BLOCK".equals(severity)) {
                    blockOpen += count;
                } else if ("WARN".equals(severity)) {
                    warnOpen += count;
                }
            }
            DataQualityEventStatsVO.DomainStat stat =
                    domainMap.computeIfAbsent(domain, k -> {
                        DataQualityEventStatsVO.DomainStat s = new DataQualityEventStatsVO.DomainStat();
                        s.setDomain(k);
                        return s;
                    });
            stat.setTotal(stat.getTotal() + count);
            if (isOpen) {
                stat.setOpen(stat.getOpen() + count);
            }
        }
        List<DataQualityEventStatsVO.DomainStat> domains = new ArrayList<>(domainMap.values());
        domains.sort(Comparator.comparingLong(DataQualityEventStatsVO.DomainStat::getOpen).reversed()
                .thenComparing(Comparator.comparingLong(DataQualityEventStatsVO.DomainStat::getTotal).reversed())
                .thenComparing(DataQualityEventStatsVO.DomainStat::getDomain));
        vo.setTotal(total);
        vo.setOpen(open);
        vo.setBlockOpen(blockOpen);
        vo.setWarnOpen(warnOpen);
        vo.setDomains(domains);
        return vo;
    }

    @Override
    public void handle(Long id, String action, Long adminUserId) {
        String act = action == null ? "" : action.trim().toUpperCase();
        String target = switch (act) {
            case "HANDLE" -> "HANDLED";
            case "IGNORE" -> "IGNORED";
            default -> throw new BizException("处理方式只能是 HANDLE 或 IGNORE");
        };
        DataQualityEvent event = eventMapper.selectById(id);
        if (event == null) {
            throw new BizException("数据质量事件不存在");
        }
        if (!"OPEN".equals(event.getStatus())) {
            throw new BizException("该事件已处理，请勿重复操作");
        }
        int rows = eventMapper.update(null, new LambdaUpdateWrapper<DataQualityEvent>()
                .eq(DataQualityEvent::getId, id)
                .eq(DataQualityEvent::getStatus, "OPEN")
                .set(DataQualityEvent::getStatus, target)
                .set(DataQualityEvent::getHandledBy, adminUserId)
                .set(DataQualityEvent::getHandledAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("事件状态已变更，请刷新后重试");
        }
    }

    private Map<Long, String> operatorNames(List<DataQualityEvent> events) {
        List<Long> ids = events.stream()
                .map(DataQualityEvent::getHandledBy)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            // 不可变空 Map 的 get(null) 会直接 NPE（历史事件 handledBy 为空是常态）
            return java.util.Collections.emptyMap();
        }
        return userMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(User::getId, this::displayName, (a, b) -> a));
    }

    private String displayName(User user) {
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername();
    }

    private DataQualityEventVO toVO(DataQualityEvent event, String handledByName) {
        DataQualityEventVO vo = new DataQualityEventVO();
        vo.setId(event.getId());
        vo.setDomain(event.getDomain());
        vo.setRuleCode(event.getRuleCode());
        vo.setSeverity(event.getSeverity());
        vo.setBizKey(event.getBizKey());
        vo.setDetail(event.getDetail());
        vo.setStatus(event.getStatus());
        vo.setHandledBy(event.getHandledBy());
        vo.setHandledByName(handledByName);
        vo.setHandledAt(event.getHandledAt());
        vo.setEventDay(event.getEventDay());
        vo.setCreatedAt(event.getCreatedAt());
        return vo;
    }

    private static String normalizeUpper(String value) {
        return value == null ? "" : value.trim().toUpperCase();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String truncate(String detail) {
        String text = Objects.toString(detail, "");
        return text.length() <= DETAIL_MAX ? text : text.substring(0, DETAIL_MAX);
    }
}
