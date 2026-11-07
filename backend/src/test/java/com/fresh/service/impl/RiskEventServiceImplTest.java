package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.RiskEventStatsVO;
import com.fresh.entity.RiskEvent;
import com.fresh.mapper.RiskEventMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 风控事件写入与统计口径回归（不连库）。
 */
@ExtendWith(MockitoExtension.class)
class RiskEventServiceImplTest {

    @Mock
    private RiskEventMapper riskEventMapper;

    @InjectMocks
    private RiskEventServiceImpl riskEventService;

    @Test
    @DisplayName("REJECT 事件落库：决策为 REJECT，超长证据截断到列宽 500")
    void recordRejectPersistsRejectDecisionAndTruncatesEvidence() {
        String evidence = "x".repeat(600);
        riskEventService.recordReject("COUPON_CLAIM", "DEVICE", "dev-1",
                "COUPON_DEVICE_DAILY_LIMIT", evidence);

        ArgumentCaptor<RiskEvent> captor = ArgumentCaptor.forClass(RiskEvent.class);
        verify(riskEventMapper).insert(captor.capture());
        RiskEvent saved = captor.getValue();
        assertEquals("COUPON_CLAIM", saved.getScene());
        assertEquals("DEVICE", saved.getSubjectType());
        assertEquals("dev-1", saved.getSubjectId());
        assertEquals("COUPON_DEVICE_DAILY_LIMIT", saved.getRuleCode());
        assertEquals("REJECT", saved.getDecision());
        assertEquals(500, saved.getEvidence().length());
        assertNotNull(saved.getCreatedAt());
    }

    @Test
    @DisplayName("统计口径：总量与 PASS/REJECT/REVIEW 计数来自决策分组")
    void statsAggregatesDecisionCounts() {
        when(riskEventMapper.selectMaps(any(Wrapper.class))).thenReturn(
                List.of(group("SECKILL", 3L), group("COUPON_CLAIM", 2L)),
                List.of(group("SECKILL_USER_DAILY_LIMIT", 2L)),
                List.of(group("REJECT", 4L), group("PASS", 1L)));

        RiskEventStatsVO stats = riskEventService.stats(7, null);

        assertEquals(5L, stats.getTotal());
        assertEquals(4L, stats.getRejectCount());
        assertEquals(1L, stats.getPassCount());
        assertEquals(0L, stats.getReviewCount());
        assertEquals(2, stats.getByScene().size());
        assertEquals(1, stats.getByRule().size());
        assertEquals(2, stats.getByDecision().size());
    }

    @Test
    @DisplayName("分页参数兜底：page<1 归一为 1，size>200 截断为 200")
    void pageClampsPagination() {
        when(riskEventMapper.selectPage(any(Page.class), any(Wrapper.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        riskEventService.page(null, null, null, null, "REJECT", 7, 0, 9999);

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(riskEventMapper).selectPage(pageCaptor.capture(), any(Wrapper.class));
        Page<?> page = pageCaptor.getValue();
        assertEquals(1L, page.getCurrent());
        assertEquals(200L, page.getSize());
    }

    private Map<String, Object> group(String key, long count) {
        return Map.of("grp", key, "cnt", count);
    }
}
