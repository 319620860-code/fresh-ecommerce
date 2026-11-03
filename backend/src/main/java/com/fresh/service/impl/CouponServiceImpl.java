package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.MemberLevelRule;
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
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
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

    /** 自代理（@Lazy 打破自引用循环）：新人券逐张经代理走 claim 的事务与风控，口径与手动领取完全一致 */
    @Autowired
    @org.springframework.context.annotation.Lazy
    private CouponService self;

    /** 领取频控：用户级「最近一次领取时间戳」，间隔 < 800ms 视为刷接口，拒绝 */
    private static final ConcurrentHashMap<Long, Long> LAST_CLAIM_AT = new ConcurrentHashMap<>();

    /**
     * P1-2：定时淘汰过期频控记录，避免长期运行内存无限增长。
     * 该 Map 仅在「最近一次领取」语义下有意义（800ms 窗口），超过保留期的条目可安全清除。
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
    public void createTemplate(com.fresh.dto.AdminCouponForm form) {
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
        if (discount) {
            BigDecimal rate = form.getDiscountRate();
            if (rate == null || rate.compareTo(BigDecimal.ZERO) <= 0
                    || rate.compareTo(BigDecimal.ONE) >= 0) {
                throw new BizException("折扣率必须大于 0 且小于 1（如 0.85 表示 85 折）");
            }
            if (form.getDiscountCap() != null && form.getDiscountCap().compareTo(BigDecimal.ZERO) < 0) {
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
        LocalDateTime now = LocalDateTime.now();
        CouponTemplate t = new CouponTemplate();
        t.setTemplateCode("ADM-" + System.currentTimeMillis() % 100000);
        t.setName(form.getName().trim());
        t.setType(discount ? "DISCOUNT" : "FULL_REDUCTION");
        t.setThreshold(threshold);
        t.setAmount(discount ? BigDecimal.ZERO : amount);
        t.setDiscountRate(discount ? form.getDiscountRate() : null);
        t.setDiscountCap(discount ? (form.getDiscountCap() == null ? BigDecimal.ZERO : form.getDiscountCap()) : null);
        t.setScope(scope);
        t.setScopeIds(scopeIds);
        t.setMemberLevelId(memberLevelId);
        t.setPerLimit(form.getPerLimit() == null ? 1 : form.getPerLimit());
        t.setTotalCount(form.getTotalCount() == null ? 1000 : form.getTotalCount());
        t.setClaimedCount(0);
        t.setValidDays(form.getValidDays() == null ? 30 : form.getValidDays());
        t.setStatus(1);
        t.setStartTime(now);
        t.setEndTime(now.plusDays(90));
        t.setCreatedAt(now);
        couponTemplateMapper.insert(t);
    }

    @Override
    public List<CouponTemplateVO> listClaimable(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        List<CouponTemplate> templates = couponTemplateMapper.selectList(new LambdaQueryWrapper<CouponTemplate>()
                .eq(CouponTemplate::getStatus, 1)
                .le(CouponTemplate::getStartTime, now)
                .ge(CouponTemplate::getEndTime, now));
        Map<Long, Long> claimedByMe = userCouponMapper.selectList(new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId))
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
        if (now.isBefore(tpl.getStartTime()) || now.isAfter(tpl.getEndTime())) {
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
        if (tpl.getTemplateCode() != null && tpl.getTemplateCode().startsWith("NEW")) {
            Long paidCount = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                    .eq(Order::getUserId, userId).isNotNull(Order::getPayTime));
            if (paidCount != null && paidCount > 0) {
                throw new BizException("新人券仅限首单前领取");
            }
            String dev = deviceId == null ? "" : deviceId.trim();
            if (!dev.isEmpty()) {
                java.util.List<Long> newTplIds = new java.util.ArrayList<>();
                for (com.fresh.entity.CouponTemplate t : couponTemplateMapper.selectList(null)) {
                    if (t.getTemplateCode() != null && t.getTemplateCode().startsWith("NEW")) {
                        newTplIds.add(t.getId());
                    }
                }
                if (!newTplIds.isEmpty()) {
                    Long devClaimed = userCouponMapper.selectCount(new LambdaQueryWrapper<com.fresh.entity.UserCoupon>()
                            .eq(com.fresh.entity.UserCoupon::getDeviceId, dev)
                            .in(com.fresh.entity.UserCoupon::getTemplateId, newTplIds));
                    if (devClaimed != null && devClaimed > 0) {
                        throw new BizException("该设备已领取过新人券");
                    }
                }
            }
        }
        // 3. 库存：不限量或仍有库存
        int claimed = tpl.getClaimedCount() == null ? 0 : tpl.getClaimedCount();
        if (tpl.getTotalCount() != null && tpl.getTotalCount() > 0 && claimed >= tpl.getTotalCount()) {
            throw new BizException("优惠券已被抢光");
        }
        // 4. 限领张数
        long mine = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId).eq(UserCoupon::getTemplateId, templateId));
        int perLimit = tpl.getPerLimit() == null ? 1 : tpl.getPerLimit();
        if (mine >= perLimit) {
            throw new BizException("该券每人限领 " + perLimit + " 张");
        }
        // 4.5 频控：同一用户 800ms 内只能领取一次，防脚本刷接口。
        // 放在「限领」之后：已领满的重复点击应得到限领语义，而不是被频控模糊；
        // 只在发券成功后写窗口，失败的请求不占窗口（与镜像同序）。
        long throttleStart = System.currentTimeMillis();
        Long prev = LAST_CLAIM_AT.get(userId);
        if (prev != null && throttleStart - prev < 800) {
            throw new BizException("操作过于频繁，请稍后再试");
        }
        // 5. 发券
        UserCoupon uc = new UserCoupon();
        uc.setDeviceId(deviceId == null || deviceId.trim().isEmpty() ? null : deviceId.trim());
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
                .apply("total_count = 0 OR claimed_count < total_count")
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
     */
    @Override
    @Transactional
    public void releaseByOrderNo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return;
        }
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
                self.claim(userId, tpl.getId(), null);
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
}
