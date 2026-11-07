package com.fresh.service;

import com.fresh.dto.CompetitorBatchImportForm;
import com.fresh.entity.CompetitorCityReconcile;
import com.fresh.entity.CompetitorCrawlBatch;
import com.fresh.mapper.CompetitorCityReconcileMapper;
import com.fresh.mapper.CompetitorCrawlBatchMapper;
import com.fresh.mapper.CompetitorSkuSnapshotMapper;
import com.fresh.mapper.CompetitorStoreSnapshotMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * P0-4 竞品快照库契约测试：首批实测计数、城市对账、空成功不计成功。
 */
@ExtendWith(MockitoExtension.class)
class CompetitorSnapshotContractTest {

    @Mock
    private CompetitorCrawlBatchMapper batchMapper;

    @Mock
    private CompetitorStoreSnapshotMapper storeMapper;

    @Mock
    private CompetitorSkuSnapshotMapper skuMapper;

    @Mock
    private CompetitorCityReconcileMapper cityReconcileMapper;

    @InjectMocks
    private CompetitorSnapshotService service;

    @Test
    @DisplayName("七鲜种子：71 家门店，7 城市合计 71，城市×业态拆分自洽")
    void qifreshSeedKeepsMeasuredTotals() {
        CompetitorBatchImportForm form = CompetitorSeedData.qifresh();

        assertEquals(71, form.getStores().size());
        assertEquals(71, form.getReportedTotal());
        assertEquals(7, form.getEndpointCount());

        Map<String, Integer> byCity = new TreeMap<>();
        for (CompetitorBatchImportForm.StoreItem store : form.getStores()) {
            byCity.merge(store.getCity(), 1, Integer::sum);
        }
        assertEquals(Map.of("北京", 40, "天津", 10, "广州", 10, "深圳", 6,
                "上海", 2, "廊坊", 2, "佛山", 1), byCity);

        int reportedSum = form.getCityCounts().stream()
                .filter(c -> "ALL".equals(c.getStoreFormat()))
                .mapToInt(CompetitorBatchImportForm.CityCountItem::getReportedTotal)
                .sum();
        assertEquals(71, reportedSum);

        long emptyHours = form.getStores().stream()
                .filter(s -> s.getOnlineStart() == null || s.getOnlineEnd() == null)
                .count();
        assertEquals(1, emptyHours);
    }

    @Test
    @DisplayName("朴朴种子：43 接口 / 127 SKU / 2 门店；叮咚种子：8/8")
    void pupuAndDingdongSeedsKeepMeasuredCounts() {
        CompetitorBatchImportForm pupu = CompetitorSeedData.pupu();
        assertEquals(43, pupu.getEndpointCount());
        assertEquals(127, pupu.getSkus().size());
        assertEquals(2, pupu.getSkus().stream().map(CompetitorBatchImportForm.SkuItem::getStoreName)
                .distinct().count());
        assertNull(pupu.getReportedTotal());

        CompetitorBatchImportForm dingdong = CompetitorSeedData.dingdong();
        assertEquals(8, dingdong.getEndpointCount());
        assertEquals(8, dingdong.getReportedTotal());
        assertEquals(8, dingdong.getActualCount());
    }

    @Test
    @DisplayName("状态判定：差额非 0 / 空成功 > 0 / 城市对账不一致 均为 DEGRADED")
    void statusRules() {
        assertEquals("OK", CompetitorSnapshotService.resolveStatus(71, 71, 0, false));
        assertEquals("DEGRADED", CompetitorSnapshotService.resolveStatus(71, 69, 0, false));
        assertEquals("DEGRADED", CompetitorSnapshotService.resolveStatus(71, 71, 2, false));
        assertEquals("DEGRADED", CompetitorSnapshotService.resolveStatus(71, 71, 0, true));
        assertEquals("OK", CompetitorSnapshotService.resolveStatus(null, 127, 0, false));
    }

    @Test
    @DisplayName("导入：空成功单列计数，success_count 必须剔除空成功")
    void emptySuccessIsNotCountedAsSuccess() {
        when(batchMapper.selectCount(any())).thenReturn(0L);
        when(storeMapper.selectCount(any())).thenReturn(0L);
        when(skuMapper.selectCount(any())).thenReturn(0L);

        CompetitorBatchImportForm form = new CompetitorBatchImportForm();
        form.setBatchKey("test-empty-success");
        form.setCompetitor("PUPU");
        form.setSource("APP");
        form.setEvidenceLevel("L1");
        form.setEndpointCount(10);
        form.setActualCount(7);
        form.setFailedCount(1);
        form.setEmptySuccessCount(2);
        form.setStores(new ArrayList<>());
        form.setSkus(new ArrayList<>());
        form.setCityCounts(new ArrayList<>());

        service.importBatch(form);

        ArgumentCaptor<CompetitorCrawlBatch> captor = ArgumentCaptor.forClass(CompetitorCrawlBatch.class);
        org.mockito.Mockito.verify(batchMapper).insert(captor.capture());
        CompetitorCrawlBatch saved = captor.getValue();
        assertEquals(7, saved.getSuccessCount());
        assertEquals(2, saved.getEmptySuccessCount());
        assertEquals("DEGRADED", saved.getStatus());
        assertTrue(saved.getStatusReason().contains("空成功 2 条"));
        assertNotNull(saved.getStatusReason());
    }

    @Test
    @DisplayName("城市×业态对账：实采数与自报数不符时批次 DEGRADED")
    void cityReconcileMismatchDegradesBatch() {
        when(batchMapper.selectCount(any())).thenReturn(0L);
        when(storeMapper.selectCount(any())).thenReturn(0L);
        when(skuMapper.selectCount(any())).thenReturn(0L);

        CompetitorBatchImportForm form = new CompetitorBatchImportForm();
        form.setBatchKey("test-city-mismatch");
        form.setCompetitor("QIFRESH");
        form.setSource("API");
        form.setEvidenceLevel("L1");
        form.setEndpointCount(1);
        form.setReportedTotal(2);
        form.setActualCount(1);

        CompetitorBatchImportForm.StoreItem store = new CompetitorBatchImportForm.StoreItem();
        store.setCity("北京");
        store.setStoreFormat("SUPERMARKET");
        store.setStoreName("测试门店");
        form.setStores(List.of(store));

        CompetitorBatchImportForm.CityCountItem city = new CompetitorBatchImportForm.CityCountItem();
        city.setCity("北京");
        city.setStoreFormat("SUPERMARKET");
        city.setReportedTotal(2);
        form.setCityCounts(List.of(city));

        service.importBatch(form);

        ArgumentCaptor<CompetitorCrawlBatch> captor = ArgumentCaptor.forClass(CompetitorCrawlBatch.class);
        org.mockito.Mockito.verify(batchMapper).insert(captor.capture());
        assertEquals("DEGRADED", captor.getValue().getStatus());
        assertTrue(captor.getValue().getStatusReason().contains("北京/SUPERMARKET 2≠1"));

        ArgumentCaptor<CompetitorCityReconcile> cityCaptor = ArgumentCaptor.forClass(CompetitorCityReconcile.class);
        org.mockito.Mockito.verify(cityReconcileMapper).insert(cityCaptor.capture());
        assertEquals(1, cityCaptor.getValue().getActualCount());
        assertEquals(2, cityCaptor.getValue().getReportedTotal());
    }
}
