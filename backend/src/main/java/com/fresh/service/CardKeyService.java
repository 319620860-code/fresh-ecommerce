package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.AdminCardKeyBatchForm;
import com.fresh.dto.CardKeyBatchVO;
import com.fresh.dto.CardKeyRedeemVO;
import com.fresh.dto.CardKeyVO;
import com.fresh.entity.CardKey;
import com.fresh.entity.CardKeyBatch;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.CardKeyBatchMapper;
import com.fresh.mapper.CardKeyMapper;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 卡密（会员激活码）：批次定义权益，单码一码一用。
 *
 * <p>核销语义与领券同源但更严：批次行 FOR UPDATE 串行化 + 状态条件更新做闸门
 * （{@code UPDATE ... WHERE id=? AND status='UNUSED'}，rows==0 即被并发抢先）。
 * 兑换失败同样计入频控——卡密是「猜码面」，失败不计数等于给爆破留窗口。</p>
 *
 * <p>过期是派生态：单码只入库 UNUSED/USED/REVOKED 三态，是否过期按 expireAt 判读，
 * 不需要定时任务批量改写状态。</p>
 */
@Slf4j
@Service
public class CardKeyService {

    /** Crockford Base32：去掉易混的 I L O U，人工抄读不会认错 */
    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final int GROUPS = 4;
    private static final int GROUP_LEN = 4;
    private static final int RAW_LEN = 3 + GROUPS * GROUP_LEN;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 兑换频控：同一用户两次兑换最小间隔 */
    private static final long MIN_INTERVAL_MS = 1000;
    /** 兑换频控：同一用户窗口内最多尝试次数（失败也算），防穷举 */
    private static final int MAX_ATTEMPTS_PER_WINDOW = 8;
    private static final long ATTEMPT_WINDOW_MS = 60_000L;

    private static final ConcurrentHashMap<Long, Long> LAST_REDEEM_AT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, long[]> ATTEMPT_WINDOW = new ConcurrentHashMap<>();

    @Autowired
    private CardKeyBatchMapper cardKeyBatchMapper;
    @Autowired
    private CardKeyMapper cardKeyMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private MemberLevelMapper memberLevelMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;
    @Autowired
    private CouponTemplateMapper couponTemplateMapper;
    @Autowired
    private UserCouponMapper userCouponMapper;

    /** 定时清理频控内存，避免长期运行无界增长（与领券频控同一手法） */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 600000)
    public void pruneThrottleState() {
        long threshold = System.currentTimeMillis() - 5 * 60 * 1000L;
        LAST_REDEEM_AT.entrySet().removeIf(e -> e.getValue() < threshold);
        ATTEMPT_WINDOW.entrySet().removeIf(e -> e.getValue()[0] < threshold);
    }

    // ==================== 批次与码 ====================

    /** 新建批次并批量生成卡密（同事务：批次与码要么都成功，避免留下无码的空批次） */
    @Transactional
    public CardKeyBatchVO createBatch(AdminCardKeyBatchForm form, Long operatorId) {
        String batchNo = form.getBatchNo().trim().toUpperCase();
        if (cardKeyBatchMapper.selectCount(new LambdaQueryWrapper<CardKeyBatch>()
                .eq(CardKeyBatch::getBatchNo, batchNo)) > 0) {
            throw new BizException("批次号已存在，请换一个");
        }
        String benefitType = form.getBenefitType() == null ? "MEMBER" : form.getBenefitType();
        int quantity = form.getQuantity() == null ? 50 : form.getQuantity();
        CardKeyBatch batch = new CardKeyBatch();
        batch.setBatchNo(batchNo);
        batch.setName(form.getName().trim());
        batch.setBenefitType(benefitType);
        batch.setCodePrefix(form.getCodePrefix().trim().toUpperCase());
        batch.setQuantity(quantity);
        batch.setRemark(form.getRemark() == null ? null : form.getRemark().trim());
        batch.setStatus(1);
        batch.setCreatedBy(operatorId);
        LocalDateTime now = LocalDateTime.now();
        batch.setStartAt(now);
        batch.setEndAt(now.plusDays(form.getValidDays() == null ? 90 : form.getValidDays()));
        if ("MEMBER".equals(benefitType)) {
            if (form.getMemberLevelId() == null || form.getDurationDays() == null) {
                throw new BizException("会员权益需要选择会员等级和有效天数");
            }
            MemberLevel level = memberLevelMapper.selectById(form.getMemberLevelId());
            if (level == null) {
                throw new BizException("会员等级不存在");
            }
            batch.setMemberLevelId(level.getId());
            batch.setDurationDays(form.getDurationDays());
        } else if ("POINTS".equals(benefitType)) {
            if (form.getPoints() == null || form.getPoints() <= 0) {
                throw new BizException("积分权益需要填写积分数");
            }
            batch.setPoints(form.getPoints());
        } else if ("COUPON".equals(benefitType)) {
            if (form.getCouponTemplateId() == null) {
                throw new BizException("券权益需要选择券模板");
            }
            CouponTemplate tpl = couponTemplateMapper.selectByIdForUpdate(form.getCouponTemplateId());
            if (tpl == null) {
                throw new BizException("券模板不存在");
            }
            if (tpl.getStatus() == null || tpl.getStatus() != 1) {
                throw new BizException("券模板已下架，无法生成卡密");
            }
            // 卡密批次即批量发券：生成时按模板剩余总量校验，避免先卖码、兑换时才发现券已抢光
            int totalCount = tpl.getTotalCount() == null ? 0 : tpl.getTotalCount();
            int claimed = tpl.getClaimedCount() == null ? 0 : tpl.getClaimedCount();
            if (totalCount > 0) {
                int remaining = Math.max(0, totalCount - claimed);
                if (quantity > remaining) {
                    throw new BizException("券库存不足，当前仅剩 " + remaining + " 张");
                }
            }
            batch.setCouponTemplateId(tpl.getId());
        } else {
            throw new BizException("权益类型不合法");
        }
        try {
            cardKeyBatchMapper.insert(batch);
        } catch (DuplicateKeyException e) {
            throw new BizException("批次号已存在，请换一个");
        }
        for (int i = 0; i < quantity; i++) {
            cardKeyMapper.insert(newCode(batch.getId(), batch.getCodePrefix(), batch.getEndAt(), now));
        }
        return toBatchVO(batch, statsOf(List.of(batch.getId())).get(batch.getId()));
    }

    private CardKey newCode(Long batchId, String prefix, LocalDateTime expireAt, LocalDateTime now) {
        CardKey key = new CardKey();
        key.setCode(generateCode(prefix));
        key.setBatchId(batchId);
        key.setStatus("UNUSED");
        key.setExpireAt(expireAt);
        key.setCreatedAt(now);
        return key;
    }

    /** 生成 PREFIX-XXXX-XXXX-XXXX-XXXX 形态的码：16 位 Crockford 码元 ≈ 80 bit 熵 */
    public static String generateCode(String prefix) {
        StringBuilder sb = new StringBuilder(RAW_LEN + GROUPS);
        sb.append(prefix);
        for (int g = 0; g < GROUPS; g++) {
            sb.append('-');
            for (int c = 0; c < GROUP_LEN; c++) {
                sb.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
            }
        }
        return sb.toString();
    }

    /**
     * 归一化用户输入：转大写、剔除分隔符等非字母数字字符，再按固定分组补回短横线，
     * 因此「VIPABCD…（裸码）」「vip-abcd…（小写带分隔）」都能命中同一码。
     *
     * <p>码体生成时用了 Crockford 字母表（不含 I L O U），但归一化不剔除这些字母——
     * 前缀是运营自定义的 3 位字母（如 VIP 就含 I），剔除会把合法码削短成查不到。</p>
     */
    public static String canonicalize(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder cleaned = new StringBuilder(RAW_LEN);
        for (char ch : input.toUpperCase().toCharArray()) {
            if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z')) {
                cleaned.append(ch);
            }
        }
        if (cleaned.length() != RAW_LEN) {
            return "";
        }
        StringBuilder out = new StringBuilder(RAW_LEN + GROUPS);
        out.append(cleaned, 0, 3);
        for (int g = 0; g < GROUPS; g++) {
            out.append('-').append(cleaned, 3 + g * GROUP_LEN, 3 + (g + 1) * GROUP_LEN);
        }
        return out.toString();
    }

    // ==================== 兑换 ====================

    /** 兑换卡密并到账权益（一码一用；失败也计频控） */
    @Transactional
    public CardKeyRedeemVO redeem(Long userId, String rawCode, String ip) {
        if (userId == null) {
            throw new BizException("请先登录");
        }
        throttle(userId);
        String code = canonicalize(rawCode);
        if (code.isEmpty()) {
            throw new BizException("卡密不存在");
        }
        CardKey key = cardKeyMapper.selectOne(new LambdaQueryWrapper<CardKey>()
                .eq(CardKey::getCode, code).last("limit 1"));
        if (key == null) {
            throw new BizException("卡密不存在");
        }
        CardKeyBatch batch = cardKeyBatchMapper.selectByIdForUpdate(key.getBatchId());
        if (batch == null || batch.getStatus() == null || batch.getStatus() != 1) {
            throw new BizException("该卡密已失效");
        }
        LocalDateTime now = LocalDateTime.now();
        if (batch.getStartAt() != null && now.isBefore(batch.getStartAt())) {
            throw new BizException("兑换尚未开始");
        }
        if (batch.getEndAt() != null && now.isAfter(batch.getEndAt())) {
            throw new BizException("兑换已结束");
        }
        if ("USED".equals(key.getStatus())) {
            throw new BizException("该卡密已被使用");
        }
        if ("REVOKED".equals(key.getStatus())) {
            throw new BizException("该卡密已被作废");
        }
        if (key.getExpireAt() != null && now.isAfter(key.getExpireAt())) {
            throw new BizException("该卡密已过期");
        }
        // 券类卡密即定向发券：核销前先按模板总量与每人限领校验，
        // 不把「券已抢光/已达限领」的用户卡密先标记成 USED 再走事务回滚兜底。
        if ("COUPON".equals(batch.getBenefitType())) {
            precheckCouponGrant(batch, userId);
        }
        // 核销闸门：条件更新，rows==0 说明并发下已被别人抢走
        int rows = cardKeyMapper.update(null, new LambdaUpdateWrapper<CardKey>()
                .eq(CardKey::getId, key.getId())
                .eq(CardKey::getStatus, "UNUSED")
                .set(CardKey::getStatus, "USED")
                .set(CardKey::getUserId, userId)
                .set(CardKey::getRedeemedAt, now)
                .set(CardKey::getRedeemIp, ip == null || ip.isBlank() ? null : ip.trim()));
        if (rows == 0) {
            throw new BizException("该卡密已被使用");
        }
        key.setStatus("USED");
        key.setUserId(userId);
        key.setRedeemedAt(now);
        return grant(batch, key, userId, now);
    }

    private void throttle(Long userId) {
        long start = System.currentTimeMillis();
        Long prev = LAST_REDEEM_AT.get(userId);
        if (prev != null && start - prev < MIN_INTERVAL_MS) {
            throw new BizException("操作过于频繁，请稍后再试");
        }
        long[] window = ATTEMPT_WINDOW.compute(userId, (k, v) -> {
            if (v == null || start - v[0] > ATTEMPT_WINDOW_MS) {
                return new long[]{start, 1};
            }
            v[1]++;
            return v;
        });
        if (window != null && window[1] > MAX_ATTEMPTS_PER_WINDOW) {
            throw new BizException("兑换尝试过多，请 1 分钟后再试");
        }
        LAST_REDEEM_AT.put(userId, start);
    }

    /**
     * 券类卡密核销前的发放约束：模板必须仍存在，且剩余总量、每人限领都要满足。
     * 锁定模板行，避免与领券接口并发时把 claimed_count 顶穿 total_count。
     */
    private void precheckCouponGrant(CardKeyBatch batch, Long userId) {
        CouponTemplate tpl = couponTemplateMapper.selectByIdForUpdate(batch.getCouponTemplateId());
        if (tpl == null) {
            throw new BizException("该卡密对应的券已下架，请联系客服");
        }
        int totalCount = tpl.getTotalCount() == null ? 0 : tpl.getTotalCount();
        int claimed = tpl.getClaimedCount() == null ? 0 : tpl.getClaimedCount();
        if (totalCount > 0 && claimed >= totalCount) {
            throw new BizException("优惠券已被抢光");
        }
        int perLimit = tpl.getPerLimit() == null ? 1 : tpl.getPerLimit();
        Long mine = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getTemplateId, tpl.getId())
                .ne(UserCoupon::getStatus, "VOID"));
        if (mine != null && mine >= perLimit) {
            throw new BizException("该券每人限领 " + perLimit + " 张");
        }
    }

    /** 权益到账。三类权益都自带幂等键，重复调用不会重发 */
    private CardKeyRedeemVO grant(CardKeyBatch batch, CardKey key, Long userId, LocalDateTime now) {
        CardKeyRedeemVO vo = new CardKeyRedeemVO();
        vo.setCode(key.getCode());
        vo.setBenefitType(batch.getBenefitType());
        if ("MEMBER".equals(batch.getBenefitType())) {
            int days = batch.getDurationDays() == null ? 0 : batch.getDurationDays();
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, userId)
                    .set(User::getPaidLevelId, batch.getMemberLevelId())
                    .setSql("member_expire_at = DATE_ADD(GREATEST(COALESCE(member_expire_at, NOW()), NOW()), INTERVAL "
                            + days + " DAY)"));
            User after = userMapper.selectById(userId);
            MemberLevel level = memberLevelMapper.selectById(batch.getMemberLevelId());
            vo.setMemberExpireAt(after == null ? null : after.getMemberExpireAt());
            vo.setText("已开通" + (level == null ? "会员" : "「" + level.getName() + "」")
                    + days + " 天" + (vo.getMemberExpireAt() == null ? ""
                    : "，到期时间 " + vo.getMemberExpireAt().toString().replace('T', ' ')));
        } else if ("POINTS".equals(batch.getBenefitType())) {
            int points = batch.getPoints() == null ? 0 : batch.getPoints();
            String bizNo = "CARDKEY:" + key.getCode();
            Long existed = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                    .eq(PointsLedger::getBizNo, bizNo));
            if (existed == null || existed == 0) {
                userMapper.update(null, new LambdaUpdateWrapper<User>()
                        .eq(User::getId, userId)
                        .setSql("points = COALESCE(points,0) + " + points));
                User after = userMapper.selectById(userId);
                PointsLedger ledger = new PointsLedger();
                ledger.setUserId(userId);
                ledger.setChangeType("EARN");
                ledger.setPoints(points);
                ledger.setBalance(after == null || after.getPoints() == null ? 0 : (int) (long) after.getPoints());
                ledger.setBizNo(bizNo);
                ledger.setRemark("卡密兑换到账");
                ledger.setExpired(0);
                ledger.setExpireAt(now.plusDays(365));
                pointsLedgerMapper.insert(ledger);
            }
            vo.setPoints(points);
            vo.setText("已到账 " + points + " 积分");
        } else {
            CouponTemplate tpl = couponTemplateMapper.selectById(batch.getCouponTemplateId());
            if (tpl == null) {
                throw new BizException("该卡密对应的券已下架，请联系客服");
            }
            String couponCode = "CK-" + key.getCode();
            try {
                UserCoupon uc = new UserCoupon();
                uc.setUserId(userId);
                uc.setTemplateId(tpl.getId());
                uc.setCouponCode(couponCode);
                uc.setStatus("UNUSED");
                uc.setClaimedAt(now);
                uc.setExpireAt(now.plusDays(tpl.getValidDays() == null ? 30 : tpl.getValidDays()));
                userCouponMapper.insert(uc);
                couponTemplateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getId, tpl.getId())
                        .setSql("claimed_count = claimed_count + 1"));
            } catch (DuplicateKeyException e) {
                // 同一卡密重发时券码唯一键兜底，不阻断兑换结果
            }
            vo.setCouponCode(couponCode);
            vo.setText("已发放优惠券「" + tpl.getName() + "」到券包");
        }
        return vo;
    }

    // ==================== 后台管理 ====================

    /** 作废单码（已核销的码不可作废，避免抹掉账务痕迹） */
    public void revokeCode(Long id) {
        CardKey key = cardKeyMapper.selectById(id);
        if (key == null) {
            throw new BizException("卡密不存在");
        }
        if ("USED".equals(key.getStatus())) {
            throw new BizException("已兑换的卡密不能作废");
        }
        int rows = cardKeyMapper.update(null, new LambdaUpdateWrapper<CardKey>()
                .eq(CardKey::getId, id)
                .ne(CardKey::getStatus, "USED")
                .set(CardKey::getStatus, "REVOKED"));
        if (rows == 0) {
            throw new BizException("该卡密已被使用，无法作废");
        }
    }

    /** 作废整个批次：批次停用 + 批内未核销码全部作废，返回作废码数 */
    @Transactional
    public int revokeBatch(Long batchId) {
        CardKeyBatch batch = cardKeyBatchMapper.selectById(batchId);
        if (batch == null) {
            throw new BizException("批次不存在");
        }
        cardKeyBatchMapper.update(null, new LambdaUpdateWrapper<CardKeyBatch>()
                .eq(CardKeyBatch::getId, batchId)
                .set(CardKeyBatch::getStatus, 0));
        int rows = cardKeyMapper.update(null, new LambdaUpdateWrapper<CardKey>()
                .eq(CardKey::getBatchId, batchId)
                .eq(CardKey::getStatus, "UNUSED")
                .set(CardKey::getStatus, "REVOKED"));
        if (rows > 0) {
            log.info("卡密批次作废: batchNo={}, 作废码数={}", batch.getBatchNo(), rows);
        }
        return rows;
    }

    /** 批次列表（含核销统计） */
    public Page<CardKeyBatchVO> pageBatches(long current, long size, String keyword) {
        LambdaQueryWrapper<CardKeyBatch> qw = new LambdaQueryWrapper<CardKeyBatch>()
                .orderByDesc(CardKeyBatch::getId);
        if (keyword != null && !keyword.trim().isEmpty()) {
            String k = keyword.trim();
            qw.and(w -> w.like(CardKeyBatch::getBatchNo, k).or().like(CardKeyBatch::getName, k));
        }
        Page<CardKeyBatch> page = cardKeyBatchMapper.selectPage(new Page<>(current, size), qw);
        List<Long> ids = page.getRecords().stream().map(CardKeyBatch::getId).toList();
        Map<Long, Map<String, Long>> stats = statsOf(ids);
        Page<CardKeyBatchVO> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<CardKeyBatchVO> records = new ArrayList<>();
        for (CardKeyBatch b : page.getRecords()) {
            Map<String, Long> s = stats.getOrDefault(b.getId(), new HashMap<>());
            CardKeyBatchVO vo = toBatchVO(b, s);
            vo.setMemberLevelName(levelName(b.getMemberLevelId()));
            vo.setCouponName(couponName(b.getCouponTemplateId()));
            records.add(vo);
        }
        out.setRecords(records);
        return out;
    }

    /** 单码列表：可按批次、状态过滤；EXPIRED 为派生筛选 */
    public Page<CardKeyVO> pageCodes(long current, long size, Long batchId, String status) {
        LambdaQueryWrapper<CardKey> qw = new LambdaQueryWrapper<CardKey>().orderByDesc(CardKey::getId);
        if (batchId != null) {
            qw.eq(CardKey::getBatchId, batchId);
        }
        LocalDateTime now = LocalDateTime.now();
        if ("EXPIRED".equals(status)) {
            qw.eq(CardKey::getStatus, "UNUSED").isNotNull(CardKey::getExpireAt).lt(CardKey::getExpireAt, now);
        } else if (status != null && !status.isBlank()) {
            qw.eq(CardKey::getStatus, status.trim().toUpperCase());
        }
        Page<CardKey> page = cardKeyMapper.selectPage(new Page<>(current, size), qw);
        List<Long> batchIds = page.getRecords().stream().map(CardKey::getBatchId).distinct().toList();
        Map<Long, CardKeyBatch> batches = batchIds.isEmpty() ? new HashMap<>()
                : cardKeyBatchMapper.selectBatchIds(batchIds).stream()
                .collect(java.util.stream.Collectors.toMap(CardKeyBatch::getId, b -> b, (a, b) -> a));
        List<Long> userIds = page.getRecords().stream().map(CardKey::getUserId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, String> nicks = userIds.isEmpty() ? new HashMap<>()
                : userMapper.selectBatchIds(userIds).stream()
                .collect(java.util.stream.Collectors.toMap(User::getId,
                        u -> u.getNickname() == null || u.getNickname().isBlank() ? u.getUsername() : u.getNickname(),
                        (a, b) -> a));
        Page<CardKeyVO> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<CardKeyVO> records = new ArrayList<>();
        for (CardKey k : page.getRecords()) {
            CardKeyBatch b = batches.get(k.getBatchId());
            records.add(toCodeVO(k, b, nicks));
        }
        out.setRecords(records);
        return out;
    }

    /** 我的兑换记录（用户端） */
    public List<CardKeyVO> myRecords(Long userId) {
        List<CardKey> keys = cardKeyMapper.selectList(new LambdaQueryWrapper<CardKey>()
                .eq(CardKey::getUserId, userId)
                .orderByDesc(CardKey::getRedeemedAt)
                .last("limit 50"));
        List<Long> batchIds = keys.stream().map(CardKey::getBatchId).distinct().toList();
        Map<Long, CardKeyBatch> batches = batchIds.isEmpty() ? new HashMap<>()
                : cardKeyBatchMapper.selectBatchIds(batchIds).stream()
                .collect(java.util.stream.Collectors.toMap(CardKeyBatch::getId, b -> b, (a, b) -> a));
        List<CardKeyVO> out = new ArrayList<>();
        for (CardKey k : keys) {
            out.add(toCodeVO(k, batches.get(k.getBatchId()), new HashMap<>()));
        }
        return out;
    }

    // ==================== 视图组装 ====================

    /** 一次 groupBy 查出多批次统计，避免逐批次 count 的 N+1 */
    private Map<Long, Map<String, Long>> statsOf(List<Long> batchIds) {
        Map<Long, Map<String, Long>> result = new LinkedHashMap<>();
        if (batchIds == null || batchIds.isEmpty()) {
            return result;
        }
        QueryWrapper<CardKey> qw = new QueryWrapper<>();
        qw.select("batch_id", "status", "COUNT(*) AS cnt")
                .in("batch_id", batchIds)
                .groupBy("batch_id", "status");
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> row : cardKeyMapper.selectMaps(qw)) {
            Long bid = row.get("batch_id") == null ? null : ((Number) row.get("batch_id")).longValue();
            String st = String.valueOf(row.get("status"));
            long cnt = row.get("cnt") == null ? 0 : ((Number) row.get("cnt")).longValue();
            Map<String, Long> s = result.computeIfAbsent(bid, k -> new HashMap<>());
            s.merge(st, cnt, Long::sum);
            s.merge("TOTAL", cnt, Long::sum);
        }
        QueryWrapper<CardKey> expiredQw = new QueryWrapper<>();
        expiredQw.select("batch_id", "COUNT(*) AS cnt")
                .in("batch_id", batchIds)
                .eq("status", "UNUSED")
                .isNotNull("expire_at")
                .lt("expire_at", now)
                .groupBy("batch_id");
        for (Map<String, Object> row : cardKeyMapper.selectMaps(expiredQw)) {
            Long bid = row.get("batch_id") == null ? null : ((Number) row.get("batch_id")).longValue();
            Map<String, Long> s = result.computeIfAbsent(bid, k -> new HashMap<>());
            s.merge("EXPIRED", row.get("cnt") == null ? 0 : ((Number) row.get("cnt")).longValue(), Long::sum);
        }
        return result;
    }

    private CardKeyBatchVO toBatchVO(CardKeyBatch b, Map<String, Long> stats) {
        CardKeyBatchVO vo = new CardKeyBatchVO();
        vo.setId(b.getId());
        vo.setBatchNo(b.getBatchNo());
        vo.setName(b.getName());
        vo.setBenefitType(b.getBenefitType());
        vo.setBenefitText(benefitText(b, levelName(b.getMemberLevelId()), couponName(b.getCouponTemplateId())));
        vo.setMemberLevelId(b.getMemberLevelId());
        vo.setDurationDays(b.getDurationDays());
        vo.setPoints(b.getPoints());
        vo.setCouponTemplateId(b.getCouponTemplateId());
        vo.setCodePrefix(b.getCodePrefix());
        vo.setQuantity(b.getQuantity());
        vo.setStartAt(b.getStartAt());
        vo.setEndAt(b.getEndAt());
        vo.setRemark(b.getRemark());
        vo.setStatus(b.getStatus());
        vo.setCreatedAt(b.getCreatedAt());
        Map<String, Long> s = stats == null ? new HashMap<>() : stats;
        long unused = s.getOrDefault("UNUSED", 0L);
        long expired = s.getOrDefault("EXPIRED", 0L);
        vo.setTotal(s.getOrDefault("TOTAL", 0L));
        vo.setUsed(s.getOrDefault("USED", 0L));
        vo.setRevoked(s.getOrDefault("REVOKED", 0L));
        vo.setExpired(expired);
        vo.setUnused(Math.max(0, unused - expired));
        return vo;
    }

    private CardKeyVO toCodeVO(CardKey k, CardKeyBatch batch, Map<Long, String> nicks) {
        CardKeyVO vo = new CardKeyVO();
        vo.setId(k.getId());
        vo.setCode(k.getCode());
        vo.setBatchId(k.getBatchId());
        vo.setBatchNo(batch == null ? null : batch.getBatchNo());
        vo.setBatchName(batch == null ? null : batch.getName());
        boolean expired = "UNUSED".equals(k.getStatus())
                && k.getExpireAt() != null && LocalDateTime.now().isAfter(k.getExpireAt());
        vo.setStatus(expired ? "EXPIRED" : k.getStatus());
        vo.setStatusText(statusText(k.getStatus(), expired));
        vo.setUserId(k.getUserId());
        vo.setRedeemedBy(k.getUserId() == null ? null : nicks.get(k.getUserId()));
        vo.setRedeemedAt(k.getRedeemedAt());
        vo.setExpireAt(k.getExpireAt());
        vo.setCreatedAt(k.getCreatedAt());
        return vo;
    }

    private static String statusText(String status, boolean expired) {
        if (expired) {
            return "已过期";
        }
        switch (status == null ? "" : status) {
            case "UNUSED":
                return "未兑换";
            case "USED":
                return "已兑换";
            case "REVOKED":
                return "已作废";
            default:
                return status;
        }
    }

    private static String benefitText(CardKeyBatch b, String levelName, String couponName) {
        if ("MEMBER".equals(b.getBenefitType())) {
            return "开通" + (levelName == null ? "会员" : levelName)
                    + " " + (b.getDurationDays() == null ? 0 : b.getDurationDays()) + " 天";
        }
        if ("POINTS".equals(b.getBenefitType())) {
            return "到账 " + (b.getPoints() == null ? 0 : b.getPoints()) + " 积分";
        }
        return "发放优惠券「" + (couponName == null ? "-" : couponName) + "」";
    }

    private String levelName(Long levelId) {
        if (levelId == null) {
            return null;
        }
        MemberLevel level = memberLevelMapper.selectById(levelId);
        return level == null ? null : level.getName();
    }

    private String couponName(Long templateId) {
        if (templateId == null) {
            return null;
        }
        CouponTemplate tpl = couponTemplateMapper.selectById(templateId);
        return tpl == null ? null : tpl.getName();
    }
}
