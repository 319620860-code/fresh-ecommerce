package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.algorithm.StoreDataQualityRules;
import com.fresh.common.BizException;
import com.fresh.entity.Merchant;
import com.fresh.entity.StoreDataCheck;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.StoreDataCheckMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 门店主数据质量闸门：
 * <ul>
 *   <li>写入路径（入驻建档 / 店铺资料保存 / 平台审核通过）调用校验；</li>
 *   <li>经纬度疑似互换时自动对调并回写；</li>
 *   <li>命中规则落 {@code store_data_check}，同一门店同一规则只保留最新状态。</li>
 * </ul>
 */
@Service
public class StoreDataQualityService {

    private static final Logger log = LoggerFactory.getLogger(StoreDataQualityService.class);

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private StoreDataCheckMapper storeDataCheckMapper;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    /**
     * 仅评估并回填实体字段（不落库）。用于「先查后插」的入驻建档场景。
     */
    public StoreDataQualityRules.Outcome applyToEntity(Merchant m) {
        StoreDataQualityRules.Outcome outcome = StoreDataQualityRules.evaluate(
                m.getLatitude(), m.getLongitude(),
                m.getHalfHourEnabled(), m.getBusinessStart(), m.getBusinessEnd(),
                m.getDeliveryRadiusKm());
        m.setLatitude(outcome.latitude());
        m.setLongitude(outcome.longitude());
        m.setCoordStatus(outcome.coordStatus());
        m.setDataCheckedAt(LocalDateTime.now());
        return outcome;
    }

    /**
     * 评估 + 落检查记录（merchant 行已存在；在调用方事务内执行，不单独提交）。
     */
    public StoreDataQualityRules.Outcome evaluateAndRecord(Merchant m) {
        StoreDataQualityRules.Outcome outcome = applyToEntity(m);
        syncCheckRows(m.getId(), outcome.issues());
        return outcome;
    }

    /**
     * 读取并校验单个门店：回写坐标/状态，落检查记录。
     *
     * <p>证据落库走独立事务（REQUIRES_NEW），与风控事件一致：即使审核主事务回滚，
     * 阻断记录也不会被一起抹掉；证据落库异常只告警，不影响审核决策本身。</p>
     */
    public StoreDataQualityRules.Outcome checkMerchant(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException("商家不存在");
        }
        StoreDataQualityRules.Outcome outcome = applyToEntity(m);
        org.springframework.transaction.support.TransactionTemplate evidenceTx =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        evidenceTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        try {
            evidenceTx.executeWithoutResult(status -> {
                merchantMapper.updateById(m);
                syncCheckRows(m.getId(), outcome.issues());
            });
        } catch (Exception e) {
            log.warn("门店主数据检查证据落库失败（不影响审核决策） merchantId={}", merchantId, e);
        }
        return outcome;
    }

    /**
     * 全量巡检：供每日定时任务与管理端手动触发共用。
     */
    public Map<String, Integer> checkAll() {
        List<Merchant> merchants = merchantMapper.selectList(new LambdaQueryWrapper<>());
        int scanned = 0;
        int blocked = 0;
        int corrected = 0;
        int failed = 0;
        for (Merchant m : merchants) {
            try {
                StoreDataQualityRules.Outcome outcome = checkMerchant(m.getId());
                scanned++;
                if (outcome.hasBlocking()) {
                    blocked++;
                }
                if (outcome.coordCorrected()) {
                    corrected++;
                }
            } catch (Exception e) {
                failed++;
                log.warn("门店主数据校验失败 merchantId={}", m.getId(), e);
            }
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        result.put("scanned", scanned);
        result.put("blocked", blocked);
        result.put("corrected", corrected);
        result.put("failed", failed);
        log.info("门店主数据巡检完成: 扫描 {} 家, 阻断 {} 家, 自动纠正坐标 {} 家, 失败 {} 家",
                scanned, blocked, corrected, failed);
        return result;
    }

    /** 门店当前未处理的检查记录（管理端审核弹窗展示） */
    public List<StoreDataCheck> openChecks(Long merchantId) {
        return storeDataCheckMapper.selectList(new LambdaQueryWrapper<StoreDataCheck>()
                .eq(StoreDataCheck::getMerchantId, merchantId)
                .eq(StoreDataCheck::getStatus, "OPEN")
                .orderByAsc(StoreDataCheck::getId));
    }

    private void syncCheckRows(Long merchantId, List<StoreDataQualityRules.Issue> issues) {
        if (merchantId == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Map<String, StoreDataCheck> existing = storeDataCheckMapper.selectList(
                        new LambdaQueryWrapper<StoreDataCheck>().eq(StoreDataCheck::getMerchantId, merchantId))
                .stream()
                .collect(Collectors.toMap(StoreDataCheck::getCheckCode, r -> r, (a, b) -> a));
        Map<String, StoreDataQualityRules.Issue> hits = issues.stream()
                .collect(Collectors.toMap(StoreDataQualityRules.Issue::code, i -> i, (a, b) -> a));

        for (String code : StoreDataQualityRules.CODES) {
            StoreDataCheck row = existing.get(code);
            StoreDataQualityRules.Issue hit = hits.get(code);
            if (hit != null) {
                if (row == null) {
                    StoreDataCheck created = new StoreDataCheck();
                    created.setMerchantId(merchantId);
                    created.setCheckCode(hit.code());
                    created.setSeverity(hit.severity());
                    created.setDetail(truncate(hit.detail()));
                    created.setStatus("OPEN");
                    created.setCheckedAt(now);
                    created.setCreatedAt(now);
                    storeDataCheckMapper.insert(created);
                } else {
                    row.setSeverity(hit.severity());
                    row.setDetail(truncate(hit.detail()));
                    row.setStatus("OPEN");
                    row.setCheckedAt(now);
                    storeDataCheckMapper.updateById(row);
                }
            } else if (row != null && "OPEN".equals(row.getStatus())) {
                row.setStatus("RESOLVED");
                row.setCheckedAt(now);
                storeDataCheckMapper.updateById(row);
            }
        }
    }

    private String truncate(String detail) {
        String text = Objects.toString(detail, "");
        return text.length() <= 500 ? text : text.substring(0, 500);
    }
}
