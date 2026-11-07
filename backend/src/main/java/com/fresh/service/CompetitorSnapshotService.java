package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.CompetitorBatchDetailVO;
import com.fresh.dto.CompetitorBatchImportForm;
import com.fresh.dto.CompetitorBatchVO;
import com.fresh.entity.CompetitorCityReconcile;
import com.fresh.entity.CompetitorCrawlBatch;
import com.fresh.entity.CompetitorSkuSnapshot;
import com.fresh.entity.CompetitorStoreSnapshot;
import com.fresh.mapper.CompetitorCityReconcileMapper;
import com.fresh.mapper.CompetitorCrawlBatchMapper;
import com.fresh.mapper.CompetitorSkuSnapshotMapper;
import com.fresh.mapper.CompetitorStoreSnapshotMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * P0-4 竞品只读快照库：批次导入 + 只读查询。
 *
 * <p>对账口径：{@code diff = reported_total - actual_count}，差额非 0 或空成功（errcode=0 但 data 为空）
 * 大于 0 时批次状态为 DEGRADED，不能作为对照基线。空成功单列计数，永不并入 success_count。</p>
 */
@Service
public class CompetitorSnapshotService {

    private static final Set<String> COMPETITORS = Set.of("QIFRESH", "DINGDONG", "PUPU", "HEMA", "SAMS");

    private static final Set<String> EVIDENCE_LEVELS = Set.of("L1", "L1+", "L2", "L3", "L4");

    private static final int MAX_PAGE_SIZE = 200;

    private static final String FORMAT_ALL = "ALL";

    @Autowired
    private CompetitorCrawlBatchMapper batchMapper;

    @Autowired
    private CompetitorStoreSnapshotMapper storeMapper;

    @Autowired
    private CompetitorSkuSnapshotMapper skuMapper;

    @Autowired
    private CompetitorCityReconcileMapper cityReconcileMapper;

    /**
     * 导入一个采集批次。actualCount 必须与门店/SKU 实际行数一致（无明细行的协议批次可显式指定）。
     */
    @Transactional
    public CompetitorBatchVO importBatch(CompetitorBatchImportForm form) {
        String competitor = normalize(form.getCompetitor());
        String batchKey = trim(form.getBatchKey());
        if (!COMPETITORS.contains(competitor)) {
            throw new BizException("未知竞品：" + form.getCompetitor());
        }
        if (!EVIDENCE_LEVELS.contains(trim(form.getEvidenceLevel()))) {
            throw new BizException("未知证据等级：" + form.getEvidenceLevel());
        }
        if (batchMapper.selectCount(new LambdaQueryWrapper<CompetitorCrawlBatch>()
                .eq(CompetitorCrawlBatch::getBatchKey, batchKey)) > 0) {
            throw new BizException("批次已存在：" + batchKey);
        }

        LocalDateTime capturedAt = form.getCapturedAt() == null ? LocalDateTime.now() : form.getCapturedAt();
        List<CompetitorBatchImportForm.StoreItem> stores = form.getStores() == null ? List.of() : form.getStores();
        List<CompetitorBatchImportForm.SkuItem> skus = form.getSkus() == null ? List.of() : form.getSkus();
        int rowCount = Math.max(stores.size(), skus.size());
        int actualCount = form.getActualCount() == null ? rowCount : form.getActualCount();
        if (actualCount < 0) {
            throw new BizException("实采条数不能为负数");
        }
        if (rowCount > 0 && actualCount != rowCount) {
            throw new BizException("实采条数 " + actualCount + " 与导入明细行数 " + rowCount + " 不一致");
        }

        int probes = form.getEndpointCount() == null ? actualCount : form.getEndpointCount();
        int failed = form.getFailedCount() == null ? 0 : form.getFailedCount();
        int emptySuccess = form.getEmptySuccessCount() == null ? 0 : form.getEmptySuccessCount();
        if (probes < 0 || failed < 0 || emptySuccess < 0) {
            throw new BizException("接口数与失败/空成功条数不能为负数");
        }
        if (failed + emptySuccess > probes) {
            throw new BizException("失败数 + 空成功数不能超过探测数 " + probes);
        }
        // 空成功不计入成功：success = 探测数 - 失败 - 空成功
        int success = probes - failed - emptySuccess;

        checkDuplicateStoreNames(stores);

        List<CompetitorCityReconcile> reconcileRows = buildReconcile(form);
        boolean cityMismatch = reconcileRows.stream().anyMatch(row -> row.getReportedTotal() != null
                && !row.getReportedTotal().equals(row.getActualCount()));

        CompetitorCrawlBatch batch = new CompetitorCrawlBatch();
        batch.setBatchKey(batchKey);
        batch.setCompetitor(competitor);
        batch.setCapturedAt(capturedAt);
        batch.setSource(normalize(form.getSource()));
        batch.setEvidenceLevel(trim(form.getEvidenceLevel()));
        batch.setEndpointCount(probes);
        batch.setReportedTotal(form.getReportedTotal());
        batch.setActualCount(actualCount);
        batch.setSuccessCount(success);
        batch.setEmptySuccessCount(emptySuccess);
        batch.setStatus(resolveStatus(form.getReportedTotal(), actualCount, emptySuccess, cityMismatch));
        batch.setStatusReason(buildStatusReason(form.getReportedTotal(), actualCount, success, emptySuccess,
                cityMismatch, reconcileRows));
        batch.setNote(trim(form.getNote()));
        batch.setCreatedAt(LocalDateTime.now());
        batchMapper.insert(batch);

        for (CompetitorBatchImportForm.StoreItem item : stores) {
            CompetitorStoreSnapshot row = new CompetitorStoreSnapshot();
            row.setBatchId(batch.getId());
            row.setCompetitor(competitor);
            row.setCity(trim(item.getCity()));
            row.setStoreFormat(trim(item.getStoreFormat()));
            row.setStoreName(trim(item.getStoreName()));
            row.setAddress(trim(item.getAddress()));
            row.setLatitude(item.getLatitude());
            row.setLongitude(item.getLongitude());
            row.setOnlineStart(item.getOnlineStart());
            row.setOnlineEnd(item.getOnlineEnd());
            storeMapper.insert(row);
        }

        for (CompetitorBatchImportForm.SkuItem item : skus) {
            CompetitorSkuSnapshot row = new CompetitorSkuSnapshot();
            row.setBatchId(batch.getId());
            row.setCompetitor(competitor);
            row.setStoreName(trim(item.getStoreName()));
            row.setCategoryName(trim(item.getCategoryName()));
            row.setSkuName(trim(item.getSkuName()));
            row.setSpecText(trim(item.getSpecText()));
            row.setPrice(item.getPrice());
            row.setOriginalPrice(item.getOriginalPrice());
            row.setCapturedAt(capturedAt);
            skuMapper.insert(row);
        }

        for (CompetitorCityReconcile row : reconcileRows) {
            row.setBatchId(batch.getId());
            row.setCompetitor(competitor);
            cityReconcileMapper.insert(row);
        }

        return toVO(batch);
    }

    /**
     * 导入 2026-11-07 首批实测数据；已存在同 batchKey 的批次时直接返回（幂等）。
     */
    @Transactional
    public List<CompetitorBatchVO> importSeed() {
        List<CompetitorBatchVO> result = new ArrayList<>();
        for (CompetitorBatchImportForm form : List.of(
                CompetitorSeedData.qifresh(), CompetitorSeedData.pupu(), CompetitorSeedData.dingdong())) {
            CompetitorCrawlBatch exists = batchMapper.selectOne(new LambdaQueryWrapper<CompetitorCrawlBatch>()
                    .eq(CompetitorCrawlBatch::getBatchKey, form.getBatchKey()));
            result.add(exists == null ? importBatch(form) : toVO(exists));
        }
        return result;
    }

    public List<CompetitorBatchVO> listBatches(String competitor) {
        LambdaQueryWrapper<CompetitorCrawlBatch> wrapper = new LambdaQueryWrapper<CompetitorCrawlBatch>()
                .orderByDesc(CompetitorCrawlBatch::getCapturedAt)
                .orderByDesc(CompetitorCrawlBatch::getId);
        if (StringUtils.hasText(competitor)) {
            wrapper.eq(CompetitorCrawlBatch::getCompetitor, normalize(competitor));
        }
        List<CompetitorBatchVO> result = new ArrayList<>();
        for (CompetitorCrawlBatch batch : batchMapper.selectList(wrapper)) {
            result.add(toVO(batch));
        }
        return result;
    }

    public CompetitorBatchDetailVO detail(Long batchId) {
        CompetitorCrawlBatch batch = batchMapper.selectById(batchId);
        if (batch == null) {
            throw new BizException("批次不存在：" + batchId);
        }
        CompetitorBatchDetailVO detail = new CompetitorBatchDetailVO();
        detail.setBatch(toVO(batch));
        detail.setCityReconcile(cityReconcileMapper.selectList(
                new LambdaQueryWrapper<CompetitorCityReconcile>()
                        .eq(CompetitorCityReconcile::getBatchId, batchId)
                        .orderByAsc(CompetitorCityReconcile::getCity)
                        .orderByAsc(CompetitorCityReconcile::getStoreFormat)));
        return detail;
    }

    public Page<CompetitorStoreSnapshot> pageStores(Long batchId, String competitor, String city,
                                                    String keyword, long page, long size) {
        Long targetBatch = resolveBatchId(batchId, competitor);
        Page<CompetitorStoreSnapshot> result = new Page<>(normalizePage(page), normalizeSize(size));
        if (targetBatch == null) {
            return result;
        }
        LambdaQueryWrapper<CompetitorStoreSnapshot> wrapper = new LambdaQueryWrapper<CompetitorStoreSnapshot>()
                .eq(CompetitorStoreSnapshot::getBatchId, targetBatch)
                .eq(StringUtils.hasText(competitor), CompetitorStoreSnapshot::getCompetitor, normalize(competitor))
                .eq(StringUtils.hasText(city), CompetitorStoreSnapshot::getCity, trim(city))
                .like(StringUtils.hasText(keyword), CompetitorStoreSnapshot::getStoreName, trim(keyword))
                .orderByAsc(CompetitorStoreSnapshot::getCity)
                .orderByAsc(CompetitorStoreSnapshot::getStoreName);
        return storeMapper.selectPage(result, wrapper);
    }

    public Page<CompetitorSkuSnapshot> pageSkus(Long batchId, String competitor, String storeName,
                                                String keyword, long page, long size) {
        Long targetBatch = resolveBatchId(batchId, competitor);
        Page<CompetitorSkuSnapshot> result = new Page<>(normalizePage(page), normalizeSize(size));
        if (targetBatch == null) {
            return result;
        }
        LambdaQueryWrapper<CompetitorSkuSnapshot> wrapper = new LambdaQueryWrapper<CompetitorSkuSnapshot>()
                .eq(CompetitorSkuSnapshot::getBatchId, targetBatch)
                .eq(StringUtils.hasText(competitor), CompetitorSkuSnapshot::getCompetitor, normalize(competitor))
                .eq(StringUtils.hasText(storeName), CompetitorSkuSnapshot::getStoreName, trim(storeName))
                .like(StringUtils.hasText(keyword), CompetitorSkuSnapshot::getSkuName, trim(keyword))
                .orderByAsc(CompetitorSkuSnapshot::getId);
        return skuMapper.selectPage(result, wrapper);
    }

    /**
     * 状态判定：空成功 > 0 或 上报/实采差额非 0 或 城市对账不一致 → DEGRADED。
     */
    static String resolveStatus(Integer reportedTotal, int actualCount, int emptySuccessCount, boolean cityMismatch) {
        if (emptySuccessCount > 0) {
            return "DEGRADED";
        }
        if (reportedTotal != null && reportedTotal != actualCount) {
            return "DEGRADED";
        }
        if (cityMismatch) {
            return "DEGRADED";
        }
        return "OK";
    }

    private List<CompetitorCityReconcile> buildReconcile(CompetitorBatchImportForm form) {
        if (form.getCityCounts() == null || form.getCityCounts().isEmpty()) {
            return List.of();
        }
        Map<String, Integer> actualByKey = new HashMap<>();
        if (form.getStores() != null) {
            for (CompetitorBatchImportForm.StoreItem store : form.getStores()) {
                String city = trim(store.getCity());
                String format = normalizeFormat(store.getStoreFormat());
                actualByKey.merge(city + "|" + FORMAT_ALL, 1, Integer::sum);
                if (!FORMAT_ALL.equals(format)) {
                    actualByKey.merge(city + "|" + format, 1, Integer::sum);
                }
            }
        }

        Map<String, CompetitorCityReconcile> dedup = new LinkedHashMap<>();
        for (CompetitorBatchImportForm.CityCountItem item : form.getCityCounts()) {
            String city = trim(item.getCity());
            String format = normalizeFormat(item.getStoreFormat());
            String key = city + "|" + format;
            if (dedup.containsKey(key)) {
                throw new BizException("城市对账行重复：" + city + " / " + format);
            }
            CompetitorCityReconcile row = new CompetitorCityReconcile();
            row.setCity(city);
            row.setStoreFormat(format);
            row.setReportedTotal(item.getReportedTotal());
            row.setActualCount(actualByKey.getOrDefault(key, 0));
            dedup.put(key, row);
        }
        return new ArrayList<>(dedup.values());
    }

    private String buildStatusReason(Integer reportedTotal, int actualCount, int successCount, int emptySuccessCount,
                                     boolean cityMismatch, List<CompetitorCityReconcile> reconcileRows) {
        List<String> reasons = new ArrayList<>();
        if (emptySuccessCount > 0) {
            reasons.add("空成功 " + emptySuccessCount + " 条（errcode=0 但 data 为空），已剔除不计成功");
        }
        if (reportedTotal != null && reportedTotal != actualCount) {
            reasons.add("上报 " + reportedTotal + " / 实采 " + actualCount + "，差额 " + (reportedTotal - actualCount));
        }
        if (cityMismatch) {
            List<String> mismatches = new ArrayList<>();
            for (CompetitorCityReconcile row : reconcileRows) {
                if (row.getReportedTotal() != null && !row.getReportedTotal().equals(row.getActualCount())) {
                    mismatches.add(row.getCity() + "/" + row.getStoreFormat() + " "
                            + row.getReportedTotal() + "≠" + row.getActualCount());
                }
            }
            reasons.add("城市×业态对账不一致：" + String.join("；", mismatches));
        }
        if (!reasons.isEmpty()) {
            String reason = String.join("；", reasons);
            return reason.length() > 250 ? reason.substring(0, 250) : reason;
        }
        if (reportedTotal == null) {
            return "实采 " + actualCount + " 条，成功 " + successCount + "，空成功 0；无自报口径，不做差额判定";
        }
        return "对账一致：上报 " + reportedTotal + " / 实采 " + actualCount + "，差额 0，空成功 0";
    }

    private void checkDuplicateStoreNames(List<CompetitorBatchImportForm.StoreItem> stores) {
        Set<String> names = new HashSet<>();
        for (CompetitorBatchImportForm.StoreItem store : stores) {
            String name = trim(store.getStoreName());
            if (!names.add(name)) {
                throw new BizException("同一批次门店名重复：" + name);
            }
        }
    }

    private Long resolveBatchId(Long batchId, String competitor) {
        if (batchId != null) {
            return batchId;
        }
        LambdaQueryWrapper<CompetitorCrawlBatch> wrapper = new LambdaQueryWrapper<CompetitorCrawlBatch>()
                .eq(StringUtils.hasText(competitor), CompetitorCrawlBatch::getCompetitor, normalize(competitor))
                .orderByDesc(CompetitorCrawlBatch::getCapturedAt)
                .orderByDesc(CompetitorCrawlBatch::getId)
                .last("LIMIT 1");
        CompetitorCrawlBatch latest = batchMapper.selectOne(wrapper);
        return latest == null ? null : latest.getId();
    }

    private CompetitorBatchVO toVO(CompetitorCrawlBatch batch) {
        CompetitorBatchVO vo = new CompetitorBatchVO();
        vo.setId(batch.getId());
        vo.setBatchKey(batch.getBatchKey());
        vo.setCompetitor(batch.getCompetitor());
        vo.setCapturedAt(batch.getCapturedAt());
        vo.setSource(batch.getSource());
        vo.setEvidenceLevel(batch.getEvidenceLevel());
        vo.setEndpointCount(batch.getEndpointCount());
        vo.setReportedTotal(batch.getReportedTotal());
        vo.setActualCount(batch.getActualCount());
        vo.setDiff(batch.getReportedTotal() == null ? null
                : batch.getReportedTotal() - batch.getActualCount());
        vo.setSuccessCount(batch.getSuccessCount());
        vo.setEmptySuccessCount(batch.getEmptySuccessCount());
        vo.setStatus(batch.getStatus());
        vo.setStatusReason(batch.getStatusReason());
        vo.setNote(batch.getNote());
        vo.setCreatedAt(batch.getCreatedAt());
        vo.setStoreCount(Math.toIntExact(storeMapper.selectCount(new LambdaQueryWrapper<CompetitorStoreSnapshot>()
                .eq(CompetitorStoreSnapshot::getBatchId, batch.getId()))));
        vo.setSkuCount(Math.toIntExact(skuMapper.selectCount(new LambdaQueryWrapper<CompetitorSkuSnapshot>()
                .eq(CompetitorSkuSnapshot::getBatchId, batch.getId()))));
        return vo;
    }

    private static long normalizePage(long page) {
        return page < 1 ? 1 : page;
    }

    private static long normalizeSize(long size) {
        if (size < 1) {
            return 10;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    private static String normalizeFormat(String format) {
        return StringUtils.hasText(format) ? trim(format).toUpperCase(Locale.ROOT) : FORMAT_ALL;
    }

    private static String normalize(String value) {
        return StringUtils.hasText(value) ? trim(value).toUpperCase(Locale.ROOT) : "";
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }
}
