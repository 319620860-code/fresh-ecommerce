package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.MemberLevelRule;
import com.fresh.common.RiskRejectException;
import com.fresh.dto.CouponGrantResultVO;
import com.fresh.dto.CouponStatsVO;
import com.fresh.dto.CouponTemplateDeleteVO;
import com.fresh.dto.CouponTemplateVO;
import com.fresh.dto.UserCouponVO;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.User;
import com.fresh.entity.Order;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.CouponService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 优惠券服务实现（含防刷领取频控）。
 */
@Service
public class CouponServiceImpl implements CouponService {

    @Autowired
    private CouponTemplateMapper couponTemplateMapper;
    @Autowired
    private UserCouponMapper userCouponMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private com.fresh.service.OpsAuditService opsAuditService;

    /** D3 风控阈值：同一设备当日最多领券数（<=0 关闭该规则）；默认 20 为产品确认值，与 Mock 对齐 */
    @Value("${risk.coupon.claim.daily-per-device:20}")
    private int couponClaimDailyPerDevice;

    /** 自代理（@Lazy 打破自引用循环）：新人券逐张经代理走 claim 的事务与风控，口径与手动领取完全一致 */
    @Autowired
    @org.springframework.context.annotation.Lazy
    private CouponService self;

    /**
     * 领取频控窗口（毫秒）：演示口径下关闭领取间隔限制，连续领取两张不同券不报错；
     * 与镜像 routes/user.js 的 CLAIM_THROTTLE_MS 同口径，0 表示不限间隔。
     * 每人限领、总量、会员等级、新人券/设备唯一校验仍保留。
     */
    private static final long CLAIM_THROTTLE_MS = 0L;

    /** 用户级「最近一次领取时间戳」，仅窗口 > 0 时参与判定 */
    private static final ConcurrentHashMap<Long, Long> LAST_CLAIM_AT = new ConcurrentHashMap<>();

    /**
     * P1-2：定时淘汰过期频控记录，避免长期运行内存无限增长。
     * 该 Map 仅在「最近一次领取」语义下有意义，超过保留期的条目可安全清除。
     */
    @Scheduled(fixedDelay = 600000)
    public void pruneStaleClaimMarks() {
        long threshold = System.currentTimeMillis() - 5 * 60 * 1000L;
        LAST_CLAIM_AT.entrySet().removeIf(e -> e.getValue() < threshold);
    }

    @Override
    public List<CouponTemplateVO> listAllTemplates() {
        return couponTemplateMapper.selectList(new LambdaQueryWrapper<CouponTemplate>()
                        .orderByDesc(CouponTemplate::getId)).stream()
                .map(t -> {
                    CouponTemplateVO vo = new CouponTemplateVO();
                    vo.setId(t.getId());
                    vo.setTemplateCode(t.getTemplateCode());
                    vo.setName(t.getName());
                    vo.setStatus(t.getStatus());
                    vo.setType(t.getType());
                    vo.setThreshold(t.getThreshold());
                    vo.setAmount(t.getAmount());
                    vo.setDiscountRate(t.getDiscountRate());
                    vo.setDiscountCap(t.getDiscountCap());
                    vo.setPerLimit(t.getPerLimit());
                    vo.setTotalCount(t.getTotalCount());
                    vo.setClaimedCount(t.getClaimedCount());
                    vo.setValidDays(t.getValidDays());
                    vo.setStartTime(t.getStartTime());
                    vo.setEndTime(t.getEndTime());
                    vo.setMemberLevelId(t.getMemberLevelId() == null ? 0 : t.getMemberLevelId());
                    vo.setScope(t.getScope());
                    vo.setScopeIds(t.getScopeIds());
                    vo.setLevelLocked(false);
                    return vo;
                }).toList();
    }

    @Override
    @Transactional
    public void createTemplate(com.fresh.dto.AdminCouponForm form, Long operatorId) {
        TemplateSpec spec = normalize(form);
        LocalDateTime now = LocalDateTime.now();
        CouponTemplate t = new CouponTemplate();
        t.setTemplateCode("ADM-" + System.currentTimeMillis() % 100000);
        applySpec(t, spec);
        t.setClaimedCount(0);
        t.setStatus(1);
        t.setStartTime(now);
        t.setEndTime(now.plusDays(90));
        t.setCreatedAt(now);
        couponTemplateMapper.insert(t);
        opsAuditService.record("COUPON_TEMPLATE_CREATE", "couponTemplate#" + t.getId(), operatorId,
                null, snapshot(t), "平台新建优惠券模板", t.getName());
    }

    @Override
    @Transactional
    public void updateTemplate(Long id, com.fresh.dto.AdminCouponForm form, Long operatorId) {
        CouponTemplate t = couponTemplateMapper.selectByIdForUpdate(id);
        if (t == null) {
            throw new BizException("优惠券不存在");
        }
        if (form == null) {
            throw new BizException("请填写券信息");
        }
        // 未传类型时沿用原类型：避免老客户端只改金额却因缺省值被判成「改类型」
        if (form.getType() == null) {
            form.setType(t.getType());
        }
        TemplateSpec spec = normalize(form);
        String newType = spec.discount() ? "DISCOUNT" : "FULL_REDUCTION";
        if (!newType.equals(t.getType())) {
            throw new BizException("券类型不支持修改");
        }
        long actualClaimed = countClaims(id);
        if (spec.totalCount() > 0 && spec.totalCount() < actualClaimed) {
            throw new BizException("发放总量不能小于已领取数量（当前 " + actualClaimed + " 张）");
        }
        Map<String, Object> before = snapshot(t);
        applySpec(t, spec);
        // 顺手把 claimed_count 校正为实际非 VOID 行数，避免历史脏计数继续漂移
        t.setClaimedCount((int) actualClaimed);
        couponTemplateMapper.updateById(t);
        opsAuditService.record("COUPON_TEMPLATE_UPDATE", "couponTemplate#" + id, operatorId,
                before, snapshot(t), "平台编辑优惠券模板", t.getName());
    }

    @Override
    @Transactional
    public void updateTemplateStatus(Long id, Integer status, Long operatorId) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException("券状态不合法");
        }
        CouponTemplate t = couponTemplateMapper.selectByIdForUpdate(id);
        if (t == null) {
            throw new BizException("优惠券不存在");
        }
        int before = t.getStatus() == null ? 0 : t.getStatus();
        if (before == status) {
            return;
        }
        t.setStatus(status);
        couponTemplateMapper.updateById(t);
        Map<String, Object> b = new HashMap<>();
        b.put("status", before);
        Map<String, Object> a = new HashMap<>();
        a.put("status", status);
        opsAuditService.record(status == 1 ? "COUPON_TEMPLATE_ON" : "COUPON_TEMPLATE_OFF",
                "couponTemplate#" + id, operatorId, b, a,
                status == 1 ? "平台启用优惠券模板" : "平台停用优惠券模板", t.getName());
    }

    @Override
    @Transactional
    public CouponTemplateDeleteVO deleteTemplate(Long id, Long operatorId) {
        CouponTemplate t = couponTemplateMapper.selectByIdForUpdate(id);
        if (t == null) {
            throw new BizException("优惠券不存在");
        }
        Long total = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getTemplateId, id));
        CouponTemplateDeleteVO vo = new CouponTemplateDeleteVO();
        vo.setTemplateId(id);
        if (total == null || total == 0) {
            couponTemplateMapper.deleteById(id);
            vo.setMode("DELETED");
            opsAuditService.record("COUPON_TEMPLATE_DELETE", "couponTemplate#" + id, operatorId,
                    snapshot(t), null, "平台删除无领取记录的优惠券模板", t.getName());
            return vo;
        }
        // 有领取记录不物理删除：停用模板并把未使用券置 VOID，已使用/已过期行保留以便追溯
        int voided = userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getTemplateId, id)
                .eq(UserCoupon::getStatus, "UNUSED")
                .set(UserCoupon::getStatus, "VOID"));
        couponTemplateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                .eq(CouponTemplate::getId, id)
                .set(CouponTemplate::getStatus, 0)
                .setSql("claimed_count = GREATEST(claimed_count - " + voided + ", 0)"));
        vo.setMode("VOIDED");
        vo.setVoidedCount(voided);
        vo.setKeptCount((int) (total - voided));
        Map<String, Object> after = new HashMap<>();
        after.put("status", 0);
        after.put("voidedCount", voided);
        after.put("keptCount", vo.getKeptCount());
        opsAuditService.record("COUPON_TEMPLATE_VOID", "couponTemplate#" + id, operatorId,
                snapshot(t), after, "平台作废有领取记录的优惠券模板，作废未使用券 " + voided + " 张", t.getName());
        return vo;
    }

    @Override
    public CouponStatsVO templateStats(Long id) {
        CouponTemplate t = couponTemplateMapper.selectById(id);
        if (t == null) {
            throw new BizException("优惠券不存在");
        }
        int used = countByStatus(id, "USED");
        int unused = countByStatus(id, "UNUSED");
        int expired = countByStatus(id, "EXPIRED");
        int voidCount = countByStatus(id, "VOID");
        int total = countByStatus(id, null);
        // 领取口径只计非 VOID：VOID 是发放后作废的追溯行，算进领取量会让核销率与剩余量都失真
        int claimed = total - voidCount;
        int totalCount = t.getTotalCount() == null ? 0 : t.getTotalCount();
        int stored = t.getClaimedCount() == null ? 0 : t.getClaimedCount();
        CouponStatsVO vo = new CouponStatsVO();
        vo.setTemplateId(id);
        vo.setName(t.getName());
        vo.setStatus(t.getStatus());
        vo.setTotalCount(totalCount);
        vo.setClaimedCount(claimed);
        vo.setStoredClaimedCount(stored);
        vo.setUsedCount(used);
        vo.setUnusedCount(unused);
        vo.setExpiredCount(expired);
        vo.setVoidCount(voidCount);
        vo.setRemainCount(totalCount > 0 ? Math.max(0, totalCount - claimed) : -1);
        vo.setRedeemRate(claimed == 0
                ? BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP)
                : BigDecimal.valueOf(used).divide(BigDecimal.valueOf(claimed), 4, RoundingMode.HALF_UP));
        vo.setConsistent(stored == claimed);
        return vo;
    }

    @Override
    @Transactional
    public CouponGrantResultVO grantToUsers(Long templateId, List<Long> userIds, Long operatorId) {
        if (templateId == null) {
            throw new BizException("券模板不存在");
        }
        if (userIds == null || userIds.isEmpty()) {
            throw new BizException("请选择要发放的用户");
        }
        CouponTemplate tpl = couponTemplateMapper.selectByIdForUpdate(templateId);
        if (tpl == null) {
            throw new BizException("券模板不存在");
        }
        if (tpl.getStatus() == null || tpl.getStatus() != 1) {
            throw new BizException("券模板已下架，无法发券");
        }
        LocalDateTime now = LocalDateTime.now();
        if (tpl.getEndTime() != null && !now.isBefore(tpl.getEndTime())) {
            throw new BizException("券模板已过领取期");
        }
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(userIds));
        if (ids.size() > 200) {
            throw new BizException("单次最多发放 200 个用户");
        }
        Map<Long, User> users = userMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
        int perLimit = tpl.getPerLimit() == null ? 1 : tpl.getPerLimit();
        int requiredLevel = tpl.getMemberLevelId() == null ? 0 : tpl.getMemberLevelId();
        CouponGrantResultVO result = new CouponGrantResultVO();
        result.setTemplateId(tpl.getId());
        result.setTemplateName(tpl.getName());
        result.setRequested(ids.size());
        List<CouponGrantResultVO.Detail> details = new ArrayList<>();
        List<Long> grantable = new ArrayList<>();
        for (Long userId : ids) {
            CouponGrantResultVO.Detail d = new CouponGrantResultVO.Detail();
            d.setUserId(userId);
            User u = users.get(userId);
            if (u == null) {
                d.setSuccess(false);
                d.setReason("用户不存在");
                details.add(d);
                continue;
            }
            if (requiredLevel > 0 && requiredLevel > MemberLevelRule.effectiveLevelId(u).intValue()) {
                d.setSuccess(false);
                d.setReason("该券为会员专属，用户会员等级不足");
                details.add(d);
                continue;
            }
            // 限领口径只计非 VOID：作废后的名额应释放，否则用户永远领不了新券
            Long mine = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                    .eq(UserCoupon::getUserId, userId)
                    .eq(UserCoupon::getTemplateId, templateId)
                    .ne(UserCoupon::getStatus, "VOID"));
            long held = mine == null ? 0L : mine;
            if (held >= perLimit) {
                d.setSuccess(false);
                d.setReason("该券每人限领 " + perLimit + " 张，用户已持有 " + held + " 张");
                details.add(d);
                continue;
            }
            d.setSuccess(true);
            details.add(d);
            grantable.add(userId);
        }
        int totalCount = tpl.getTotalCount() == null ? 0 : tpl.getTotalCount();
        long actualClaimed = countClaims(templateId);
        int remain = totalCount > 0 ? (int) Math.max(0, totalCount - actualClaimed) : -1;
        // 库存不够整批拒绝：部分发放会让运营误以为名单已全部到账
        if (totalCount > 0 && grantable.size() > remain) {
            throw new BizException("券库存不足，本次需发放 " + grantable.size() + " 张，仅剩 " + remain + " 张");
        }
        Map<Long, String> codes = new HashMap<>();
        for (Long userId : grantable) {
            String code = "G" + templateId + "-" + userId + "-" + Long.toString(System.nanoTime(), 36);
            UserCoupon uc = new UserCoupon();
            uc.setUserId(userId);
            uc.setTemplateId(templateId);
            uc.setCouponCode(code);
            uc.setStatus("UNUSED");
            uc.setClaimedAt(now);
            uc.setExpireAt(now.plusDays(tpl.getValidDays() == null ? 30 : tpl.getValidDays()));
            userCouponMapper.insert(uc);
            int rows = couponTemplateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                    .eq(CouponTemplate::getId, templateId)
                    // 必须自带括号：apply 片段与 eq 条件同处一个 WHERE，若写成
                    // total_count = 0 OR claimed_count < total_count，运算符优先级会让
                    // (id = ? AND total_count = 0) OR claimed_count < total_count 成立，
                    // 一次发券把「所有仍有库存」的模板计数全部 +1。
                    .apply("(total_count = 0 OR claimed_count < total_count)")
                    .setSql("claimed_count = claimed_count + 1"));
            if (rows == 0) {
                throw new BizException("优惠券已被抢光");
            }
            codes.put(userId, code);
        }
        for (CouponGrantResultVO.Detail d : details) {
            if (d.isSuccess()) {
                d.setCouponCode(codes.get(d.getUserId()));
            }
        }
        int granted = codes.size();
        result.setGranted(granted);
        result.setFailed(details.size() - granted);
        result.setDetails(details);
        result.setRemainCount(totalCount > 0
                ? (int) Math.max(0, totalCount - (actualClaimed + granted)) : -1);
        Map<String, Object> after = new HashMap<>();
        after.put("templateId", templateId);
        after.put("requested", result.getRequested());
        after.put("granted", granted);
        after.put("failed", result.getFailed());
        opsAuditService.record("COUPON_GRANT", "couponTemplate#" + templateId, operatorId,
                null, after, "平台按用户发券", tpl.getName());
        return result;
    }

    /** 券模板表单归一与校验（新建/编辑共用一套口径） */
    private TemplateSpec normalize(com.fresh.dto.AdminCouponForm form) {
        if (form == null) {
            throw new BizException("请填写券信息");
        }
        String name = form.getName() == null ? "" : form.getName().trim();
        if (name.isEmpty()) {
            throw new BizException("请填写券名称");
        }
        if (name.length() > 30) {
            throw new BizException("券名称不能超过 30 字");
        }
        boolean discount = "DISCOUNT".equals(form.getType());
        BigDecimal threshold = form.getThreshold() == null ? BigDecimal.ZERO : form.getThreshold();
        BigDecimal amount = form.getAmount() == null ? BigDecimal.ZERO : form.getAmount();
        if (!discount && amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("满减券面额必须大于 0");
        }
        if (threshold.compareTo(BigDecimal.ZERO) > 0 && amount.compareTo(threshold) >= 0) {
            throw new BizException("满减券面额不能超过使用门槛");
        }
        // R-10：折扣券参数校验——discountRate 必须落在 (0,1) 开区间，折扣上限不能为负。
        // 否则 null/0 入库即「零折优惠」（0 元购），>1 则越折越贵，都是资损口子。
        BigDecimal discountRate = null;
        BigDecimal discountCap = null;
        if (discount) {
            discountRate = form.getDiscountRate();
            if (discountRate == null || discountRate.compareTo(BigDecimal.ZERO) <= 0
                    || discountRate.compareTo(BigDecimal.ONE) >= 0) {
                throw new BizException("折扣率必须大于 0 且小于 1（如 0.85 表示 85 折）");
            }
            discountCap = form.getDiscountCap() == null ? BigDecimal.ZERO : form.getDiscountCap();
            if (discountCap.compareTo(BigDecimal.ZERO) < 0) {
                throw new BizException("折扣上限不能为负数");
            }
        }
        int memberLevelId = form.getMemberLevelId() == null ? 0 : form.getMemberLevelId();
        if (memberLevelId != 0 && memberLevelId != 2 && memberLevelId != 3) {
            throw new BizException("会员等级定向不合法");
        }
        // R-05：适用范围（ALL / CATEGORY / PRODUCT）。定向券的门槛与折扣基数
        // 由 PromotionServiceImpl 按适用商品小计计算，创建入口必须如实记录范围，
        // 不能再像历史版本那样一律写死 ALL（那会让定向券退化为全单打折）。
        String scope = form.getScope() == null || form.getScope().isBlank() ? "ALL" : form.getScope().trim();
        if (!java.util.Set.of("ALL", "CATEGORY", "PRODUCT").contains(scope)) {
            throw new BizException("适用范围不合法");
        }
        String scopeIds = form.getScopeIds() == null ? null : form.getScopeIds().trim();
        if ("ALL".equals(scope)) {
            scopeIds = null;
        } else {
            if (scopeIds == null || scopeIds.isBlank()) {
                throw new BizException(scope.equals("CATEGORY") ? "请选择适用的商品分类" : "请选择适用的商品");
            }
            try {
                java.util.List<Long> parsed = java.util.Arrays.stream(scopeIds.split(","))
                        .map(String::trim).filter(s -> !s.isEmpty()).map(Long::parseLong).toList();
                if (parsed.isEmpty()) {
                    throw new NumberFormatException();
                }
                // 落库前归一为「逗号紧贴」形态：读侧 split 时会 trim 所以功能等价，
                // 但存 "3, 4" 这种带空白的脏串会让后台回显与两侧对账多一种形态（镜像侧同规则）。
                scopeIds = parsed.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
            } catch (NumberFormatException e) {
                throw new BizException("适用范围 id 不合法");
            }
        }
        int perLimit = form.getPerLimit() == null ? 1 : form.getPerLimit();
        if (perLimit < 1) {
            throw new BizException("每人限领至少 1 张");
        }
        if (perLimit > 10) {
            throw new BizException("每人限领最多 10 张");
        }
        int totalCount = form.getTotalCount() == null ? 1000 : form.getTotalCount();
        if (totalCount < 1) {
            throw new BizException("发放总量至少 1 张");
        }
        if (totalCount > 99999) {
            throw new BizException("发放总量过大");
        }
        int validDays = form.getValidDays() == null ? 30 : form.getValidDays();
        if (validDays < 1) {
            throw new BizException("有效期至少 1 天");
        }
        if (validDays > 365) {
            throw new BizException("有效期最长 365 天");
        }
        return new TemplateSpec(name, discount, threshold, amount, discountRate, discountCap,
                memberLevelId, scope, scopeIds, perLimit, totalCount, validDays);
    }

    private void applySpec(CouponTemplate t, TemplateSpec s) {
        t.setName(s.name());
        t.setType(s.discount() ? "DISCOUNT" : "FULL_REDUCTION");
        t.setThreshold(s.threshold());
        t.setAmount(s.discount() ? BigDecimal.ZERO : s.amount());
        t.setDiscountRate(s.discount() ? s.discountRate() : null);
        t.setDiscountCap(s.discount() ? s.discountCap() : null);
        t.setScope(s.scope());
        t.setScopeIds(s.scopeIds());
        t.setMemberLevelId(s.memberLevelId());
        t.setPerLimit(s.perLimit());
        t.setTotalCount(s.totalCount());
        t.setValidDays(s.validDays());
    }

    private Map<String, Object> snapshot(CouponTemplate t) {
        Map<String, Object> m = new HashMap<>();
        m.put("templateCode", t.getTemplateCode());
        m.put("name", t.getName());
        m.put("type", t.getType());
        m.put("threshold", t.getThreshold());
        m.put("amount", t.getAmount());
        m.put("discountRate", t.getDiscountRate());
        m.put("discountCap", t.getDiscountCap());
        m.put("scope", t.getScope());
        m.put("scopeIds", t.getScopeIds());
        m.put("memberLevelId", t.getMemberLevelId());
        m.put("perLimit", t.getPerLimit());
        m.put("totalCount", t.getTotalCount());
        m.put("claimedCount", t.getClaimedCount());
        m.put("validDays", t.getValidDays());
        m.put("status", t.getStatus());
        return m;
    }

    /** 实际领取行数（只计非 VOID） */
    private long countClaims(Long templateId) {
        Long n = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getTemplateId, templateId)
                .ne(UserCoupon::getStatus, "VOID"));
        return n == null ? 0L : n;
    }

    /** status 为 null 时统计全部行 */
    private int countByStatus(Long templateId, String status) {
        LambdaQueryWrapper<UserCoupon> q = new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getTemplateId, templateId);
        if (status != null) {
            q.eq(UserCoupon::getStatus, status);
        }
        Long n = userCouponMapper.selectCount(q);
        return n == null ? 0 : n.intValue();
    }

    /** 券模板归一结果（创建/编辑共用） */
    private record TemplateSpec(String name, boolean discount, BigDecimal threshold, BigDecimal amount,
                                BigDecimal discountRate, BigDecimal discountCap, int memberLevelId,
                                String scope, String scopeIds, int perLimit, int totalCount, int validDays) {
    }

    @Override
    public List<CouponTemplateVO> listClaimable(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        List<CouponTemplate> templates = couponTemplateMapper.selectList(new LambdaQueryWrapper<CouponTemplate>()
                .eq(CouponTemplate::getStatus, 1)
                .le(CouponTemplate::getStartTime, now)
                .ge(CouponTemplate::getEndTime, now));
        Map<Long, Long> claimedByMe = userCouponMapper.selectList(new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .ne(UserCoupon::getStatus, "VOID"))
                .stream().collect(Collectors.groupingBy(UserCoupon::getTemplateId, Collectors.counting()));
        // 会员定向：取用户生效等级（成长值等级或卡密付费等级），requiredLevel > 用户等级 → 锁定展示（引导升级）
        User claimUser = userMapper.selectById(userId);
        int userLevel = MemberLevelRule.effectiveLevelId(claimUser).intValue();
        int finalUserLevel = userLevel;
        return templates.stream().map(t -> {
            CouponTemplateVO vo = new CouponTemplateVO();
            vo.setId(t.getId());
            vo.setTemplateCode(t.getTemplateCode());
            vo.setName(t.getName());
            vo.setStatus(t.getStatus());
            vo.setType(t.getType());
            vo.setThreshold(t.getThreshold());
            vo.setAmount(t.getAmount());
            vo.setDiscountRate(t.getDiscountRate());
            vo.setDiscountCap(t.getDiscountCap());
            vo.setPerLimit(t.getPerLimit());
            vo.setTotalCount(t.getTotalCount());
            vo.setClaimedCount(t.getClaimedCount());
            vo.setValidDays(t.getValidDays());
            vo.setStartTime(t.getStartTime());
            vo.setEndTime(t.getEndTime());
            long mine = claimedByMe.getOrDefault(t.getId(), 0L);
            vo.setClaimedByMe((int) mine);
            int stockLeft = (t.getTotalCount() == null || t.getTotalCount() <= 0)
                    ? Integer.MAX_VALUE : Math.max(0, t.getTotalCount() - (t.getClaimedCount() == null ? 0 : t.getClaimedCount()));
            int leftByLimit = (t.getPerLimit() == null ? 1 : t.getPerLimit()) - (int) mine;
            vo.setClaimableLeft(Math.max(0, Math.min(leftByLimit, stockLeft)));
            // 会员定向：requiredLevel > 用户等级 → 锁定展示（引导升级）
            int requiredLevel = t.getMemberLevelId() == null ? 0 : t.getMemberLevelId();
            vo.setMemberLevelId(requiredLevel);
            vo.setScope(t.getScope());
            vo.setScopeIds(t.getScopeIds());
            vo.setLevelLocked(requiredLevel > finalUserLevel);
            return vo;
        }).toList();
    }

    @Override
    @Transactional
    public void claim(Long userId, Long templateId) {
        claim(userId, templateId, null);
    }

    @Override
    @Transactional
    public void claim(Long userId, Long templateId, String deviceId) {
        // 锁定模板行后再做「限领/总量」校验与发券：并发领取按模板串行，
        // 否则 8 个并发请求会同时读到 mine=0 各发一张（第十一轮红队实证：perLimit=1 被击穿成 5 张）。
        CouponTemplate tpl = couponTemplateMapper.selectByIdForUpdate(templateId);
        if (tpl == null || tpl.getStatus() != 1) {
            throw new BizException("优惠券不存在或已下架");
        }
        LocalDateTime now = LocalDateTime.now();
        // P1-5 领券区间统一为半开区间 [start, end)：end 时刻即不可领
        if (now.isBefore(tpl.getStartTime()) || !now.isBefore(tpl.getEndTime())) {
            throw new BizException("不在领券时间内");
        }
        // 2. 会员定向：等级不够不可领取
        int requiredLevel = tpl.getMemberLevelId() == null ? 0 : tpl.getMemberLevelId();
        if (requiredLevel > 0) {
            User claimUser = userMapper.selectById(userId);
            int userLevel = MemberLevelRule.effectiveLevelId(claimUser).intValue();
            if (requiredLevel > userLevel) {
                throw new BizException("该券为会员专属，您的会员等级暂不可领取");
            }
        }
        // 2.5 新人券风控：仅限首单前领取；同一设备只能领一次（防批量注册领券套利）
        // 设备号是新人券风控的唯一标识，缺失即拒（此前缺失直接跳过校验，等于可绕过）
        String device = normalizeDevice(deviceId);
        if (tpl.getTemplateCode() != null && tpl.getTemplateCode().startsWith("NEW")) {
            Long paidCount = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                    .eq(Order::getUserId, userId).isNotNull(Order::getPayTime));
            if (paidCount != null && paidCount > 0) {
                throw new BizException("新人券仅限首单前领取");
            }
            if (device == null) {
                throw new BizException("新人券需绑定设备标识后领取");
            }
            java.util.List<Long> newTplIds = new java.util.ArrayList<>();
            for (com.fresh.entity.CouponTemplate t : couponTemplateMapper.selectList(null)) {
                if (t.getTemplateCode() != null && t.getTemplateCode().startsWith("NEW")) {
                    newTplIds.add(t.getId());
                }
            }
            if (!newTplIds.isEmpty()) {
                Long devClaimed = userCouponMapper.selectCount(new LambdaQueryWrapper<com.fresh.entity.UserCoupon>()
                        .eq(com.fresh.entity.UserCoupon::getDeviceId, device)
                        .in(com.fresh.entity.UserCoupon::getTemplateId, newTplIds));
                if (devClaimed != null && devClaimed > 0) {
                    throw new BizException("该设备已领取过新人券");
                }
            }
        }
        // 3. 库存：不限量或仍有库存
        int claimed = tpl.getClaimedCount() == null ? 0 : tpl.getClaimedCount();
        if (tpl.getTotalCount() != null && tpl.getTotalCount() > 0 && claimed >= tpl.getTotalCount()) {
            throw new BizException("优惠券已被抢光");
        }
        // 4. 限领张数（只计非 VOID：作废后的名额应释放）
        long mine = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId).eq(UserCoupon::getTemplateId, templateId)
                .ne(UserCoupon::getStatus, "VOID"));
        int perLimit = tpl.getPerLimit() == null ? 1 : tpl.getPerLimit();
        if (mine >= perLimit) {
            throw new BizException("该券每人限领 " + perLimit + " 张");
        }
        // 4.4 D3 风控：同一设备当日领券数阈值（防脚本换号批量领券）。
        // 计数取自 user_coupon.device_id 的真实领取结果。命中后只抛携带审计字段的拒绝异常，
        // 由控制器在事务回滚、连接归还后补写 REJECT 事件：本方法正持有模板行锁与一条连接，
        // 若在此处用 REQUIRES_NEW 落库会申请第二条连接，高并发下互相等待直至抽干连接池。
        if (device != null && couponClaimDailyPerDevice > 0) {
            Long deviceClaimsToday = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                    .eq(UserCoupon::getDeviceId, device)
                    .ge(UserCoupon::getClaimedAt, LocalDate.now().atStartOfDay()));
            long todayCount = deviceClaimsToday == null ? 0L : deviceClaimsToday;
            if (todayCount >= couponClaimDailyPerDevice) {
                throw new RiskRejectException("该设备今日领券次数已达上限",
                        "COUPON_CLAIM", "DEVICE", device, "COUPON_DEVICE_DAILY_LIMIT",
                        "userId=" + userId + ",templateId=" + templateId
                                + ",todayClaims=" + todayCount
                                + ",threshold=" + couponClaimDailyPerDevice);
            }
        }
        // 4.5 频控：窗口 > 0 时同一用户在该窗口内只能领取一次（演示口径设为 0 关闭）。
        // 放在「限领」之后：已领满的重复点击应得到限领语义，而不是被频控模糊；
        // 只在发券成功后写窗口，失败的请求不占窗口（与镜像同序）。
        long throttleStart = System.currentTimeMillis();
        Long prev = LAST_CLAIM_AT.get(userId);
        if (CLAIM_THROTTLE_MS > 0 && prev != null && throttleStart - prev < CLAIM_THROTTLE_MS) {
            throw new BizException("操作过于频繁，请稍后再试");
        }
        // 5. 发券
        UserCoupon uc = new UserCoupon();
        uc.setDeviceId(device);
        uc.setUserId(userId);
        uc.setTemplateId(tpl.getId());
        uc.setCouponCode("C" + tpl.getId() + "-" + userId + "-" + System.nanoTime() % 100000);
        uc.setStatus("UNUSED");
        uc.setClaimedAt(now);
        uc.setExpireAt(now.plusDays(tpl.getValidDays() == null ? 30 : tpl.getValidDays()));
        userCouponMapper.insert(uc);
        // 6. 库存 +1（条件按「列 vs 列」实时比较，不用先前读到的 claimedCount 快照，
        //    避免陈旧值让条件在并发下同时成立而超发）
        int rows = couponTemplateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                .eq(CouponTemplate::getId, tpl.getId())
                // 括号不可省：否则 OR 的优先级会让条件脱离 id，非当前模板的计数也被 +1
                .apply("(total_count = 0 OR claimed_count < total_count)")
                .setSql("claimed_count = claimed_count + 1"));
        if (rows == 0) {
            throw new BizException("优惠券已被抢光");
        }
        LAST_CLAIM_AT.put(userId, throttleStart);
    }

    @Override
    public List<UserCouponVO> myCoupons(Long userId, String status) {
        LambdaQueryWrapper<UserCoupon> wrapper = new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId).orderByDesc(UserCoupon::getClaimedAt);
        if (status != null && !status.isBlank()) {
            wrapper.eq(UserCoupon::getStatus, status);
        }
        List<UserCoupon> coupons = userCouponMapper.selectList(wrapper);
        // 清理过期券（状态仍为 UNUSED 且已过期的置为 EXPIRED，便于前端区分）
        LocalDateTime now = LocalDateTime.now();
        for (UserCoupon uc : coupons) {
            if ("UNUSED".equals(uc.getStatus()) && uc.getExpireAt() != null && uc.getExpireAt().isBefore(now)) {
                uc.setStatus("EXPIRED");
            }
        }
        // 空集合保护：selectBatchIds(empty) 会生成 `IN ()` 非法 SQL（新用户券包为空时必现）
        List<Long> tplIds = coupons.stream().map(UserCoupon::getTemplateId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, CouponTemplate> tplMap = tplIds.isEmpty()
                ? java.util.Collections.emptyMap()
                : couponTemplateMapper.selectBatchIds(tplIds)
                .stream().collect(Collectors.toMap(CouponTemplate::getId, t -> t, (a, b) -> a));
        return coupons.stream().map(uc -> {
            CouponTemplate tpl = tplMap.get(uc.getTemplateId());
            UserCouponVO vo = new UserCouponVO();
            vo.setId(uc.getId());
            vo.setTemplateId(uc.getTemplateId());
            vo.setName(tpl == null ? "优惠券" : tpl.getName());
            vo.setType(tpl == null ? "FULL_REDUCTION" : tpl.getType());
            vo.setThreshold(tpl == null ? null : tpl.getThreshold());
            vo.setAmount(tpl == null ? null : tpl.getAmount());
            vo.setDiscountRate(tpl == null ? null : tpl.getDiscountRate());
            vo.setDiscountCap(tpl == null ? null : tpl.getDiscountCap());
            vo.setScope(tpl == null ? "ALL" : tpl.getScope());
            vo.setScopeIds(tpl == null ? null : tpl.getScopeIds());
            vo.setStatus(uc.getStatus());
            vo.setCouponCode(uc.getCouponCode());
            vo.setClaimedAt(uc.getClaimedAt());
            vo.setExpireAt(uc.getExpireAt());
            return vo;
        }).toList();
    }

    @Override
    @Transactional
    public void markUsed(Long userCouponId, String orderNo) {        if (userCouponId == null) {
            return;
        }
        int rows = userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getId, userCouponId)
                .eq(UserCoupon::getStatus, "UNUSED")
                .set(UserCoupon::getStatus, "USED")
                .set(UserCoupon::getUsedAt, LocalDateTime.now())
                .set(UserCoupon::getOrderNo, orderNo));
        if (rows == 0) {
            throw new BizException("优惠券核销失败（可能已被使用）");
        }
    }

    /**
     * 取消订单时把该订单占用的券退回「未使用」。
     * 幂等：只有 status=USED 且 order_no 匹配的记录会被更新，重复调用无副作用。
     *
     * <p>P1-1 合单口径：合单券只核销在其中一个子单（通常金额最大的那张），若该子单被单独取消就释放，
     * 其余子单仍在履约却继续享受折扣，等于券被重复享受。因此组内仍有未取消子单时先不释放，
     * 整组全部取消后再对全部子单逐一释放（核销单可能不是当前这张）。</p>
     */
    @Override
    @Transactional
    public void releaseByOrderNo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return;
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        String groupNo = order == null ? null : order.getGroupNo();
        if (groupNo != null && !groupNo.isBlank() && !groupNo.equals(order.getOrderNo())) {
            // 合单子单：组内仍有任一子单未取消 → 券继续保留给整组使用
            boolean anyActive = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                            .eq(Order::getGroupNo, groupNo))
                    .stream()
                    .anyMatch(o -> !"CANCELLED".equals(o.getStatus()));
            if (anyActive) {
                return;
            }
            // 整组已全部取消：对组内全部子单逐一释放（幂等）
            for (Order child : orderMapper.selectList(new LambdaQueryWrapper<Order>()
                    .eq(Order::getGroupNo, groupNo))) {
                releaseSingleOrderCoupon(child.getOrderNo());
            }
            return;
        }
        releaseSingleOrderCoupon(orderNo);
    }

    /** 单张订单的券释放（USED → UNUSED，幂等） */
    private void releaseSingleOrderCoupon(String orderNo) {
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getOrderNo, orderNo)
                .eq(UserCoupon::getStatus, "USED")
                .set(UserCoupon::getStatus, "UNUSED")
                .set(UserCoupon::getUsedAt, null)
                .set(UserCoupon::getOrderNo, null));
    }

    @Override
    @Transactional
    public int grantCompensation(Long userId, Long orderId) {
        return grantCompensation(userId, orderId, null);
    }

    @Override
    public int grantCompensation(Long userId, Long orderId, String scene) {
        if (userId == null || orderId == null) {
            return 0;
        }
        // 补偿券模板（migration_p0p1_ops.sql 幂等种子）；缺失返回 -1 交由调用方记日志
        CouponTemplate tpl = couponTemplateMapper.selectOne(new LambdaQueryWrapper<CouponTemplate>()
                .eq(CouponTemplate::getTemplateCode, "SLA_TIMEOUT_COMP").last("limit 1"));
        if (tpl == null || tpl.getStatus() != 1) {
            return -1;
        }
        // 幂等闸门：同一订单同一场景只补一次（补偿码 = {场景前缀}-{orderId}-{templateId}）
        String code = ("FREEFREIGHT".equals(scene) ? "SLAFF-" : "SLA-") + orderId + "-" + tpl.getId();
        Long existed = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getCouponCode, code));
        if (existed != null && existed > 0) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        UserCoupon uc = new UserCoupon();
        uc.setUserId(userId);
        uc.setTemplateId(tpl.getId());
        uc.setCouponCode(code);
        uc.setStatus("UNUSED");
        uc.setClaimedAt(now);
        uc.setExpireAt(now.plusDays(tpl.getValidDays() == null ? 30 : tpl.getValidDays()));
        userCouponMapper.insert(uc);
        // 库存计数尽力而为（补偿券 totalCount=0 不限量，失败不影响补偿）
        try {
            couponTemplateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                    .eq(CouponTemplate::getId, tpl.getId())
                    .setSql("claimed_count = claimed_count + 1"));
        } catch (Exception ignored) {
            // 计数偏差可接受
        }
        return 1;
    }

    @Override
    public int grantNewbieCoupons(Long userId) {
        return grantNewbieCoupons(userId, null);
    }

    @Override
    public int grantNewbieCoupons(Long userId, String deviceId) {
        if (userId == null) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        List<CouponTemplate> newbies = couponTemplateMapper.selectList(new LambdaQueryWrapper<CouponTemplate>()
                .likeRight(CouponTemplate::getTemplateCode, "NEW")
                .eq(CouponTemplate::getStatus, 1)
                .le(CouponTemplate::getStartTime, now)
                .ge(CouponTemplate::getEndTime, now));
        int granted = 0;
        for (CouponTemplate tpl : newbies) {
            try {
                // 经自代理调用：保留 claim 的独立事务与「首单前 + 设备限领」风控；失败只影响这一张
                self.claim(userId, tpl.getId(), deviceId);
                granted++;
            } catch (Exception ignore) {
                // 已领过 / 限领满 / 被抢光：静默跳过，注册主流程不受影响
            }
        }
        if (granted > 0) {
            org.slf4j.LoggerFactory.getLogger(CouponServiceImpl.class)
                    .info("注册自动发放新人券: userId={}, 张数={}", userId, granted);
        }
        return granted;
    }

    /** 设备标识归一：去空白、空串视为未提供，超长截断到列宽（64） */
    private String normalizeDevice(String deviceId) {
        if (deviceId == null) {
            return null;
        }
        String dev = deviceId.trim();
        if (dev.isEmpty()) {
            return null;
        }
        return dev.length() <= 64 ? dev : dev.substring(0, 64);
    }
}
