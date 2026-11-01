package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.ActivityForm;
import com.fresh.dto.MerchantActivityVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.entity.SeckillActivity;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.service.MerchantActivityService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 商家活动管理实现：在 seckill_activity / presale_activity 上做归属校验后的增删改查。
 *
 * <p>归属校验：活动表无 merchantId，故通过 product.merchantId 反查，确保商家只能操作本店商品的活动。</p>
 */
@Service
public class MerchantActivityServiceImpl implements MerchantActivityService {

    /** 活动来源取值域：目前只有「节气推荐采纳」一种，NULL 表示商家自建 */
    private static final String SOLAR_TERM = "solar-term";

    @Autowired
    private SeckillActivityMapper seckillActivityMapper;
    @Autowired
    private PresaleActivityMapper presaleActivityMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;

    @Override
    public List<MerchantActivityVO> list(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        // 本店商品 id
        List<Product> mine = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .select(Product::getId, Product::getName, Product::getMainImage));
        if (mine.isEmpty()) {
            return List.of();
        }
        List<Long> ids = mine.stream().map(Product::getId).toList();
        var pmap = mine.stream()
                .collect(java.util.stream.Collectors.toMap(Product::getId, p -> p));

        List<MerchantActivityVO> list = new ArrayList<>();
        for (SeckillActivity a : seckillActivityMapper.selectList(new LambdaQueryWrapper<SeckillActivity>()
                .in(SeckillActivity::getProductId, ids)
                .orderByDesc(SeckillActivity::getStartTime))) {
            list.add(toVO("SECKILL", a.getId(), a.getProductId(),
                    pmap.get(a.getProductId()), a.getTitle(), a.getSeckillPrice(), a.getSeckillStock(),
                    a.getLimitPerUser(), a.getStartTime(), a.getEndTime(), null, a.getStatus(), a.getCreatedAt(),
                    a.getSource()));
        }
        for (PresaleActivity a : presaleActivityMapper.selectList(new LambdaQueryWrapper<PresaleActivity>()
                .in(PresaleActivity::getProductId, ids)
                .orderByDesc(PresaleActivity::getStartTime))) {
            list.add(toVO("PRESALE", a.getId(), a.getProductId(),
                    pmap.get(a.getProductId()), a.getTitle(), a.getPresalePrice(), a.getPresaleStock(),
                    a.getLimitPerUser(), a.getStartTime(), a.getEndTime(), a.getDeliveryTime(), a.getStatus(),
                    a.getCreatedAt(), a.getSource()));
        }
        list.sort((x, y) -> {
            LocalDateTime tx = x.getStartTime() == null ? LocalDateTime.MIN : x.getStartTime();
            LocalDateTime ty = y.getStartTime() == null ? LocalDateTime.MIN : y.getStartTime();
            return ty.compareTo(tx);
        });
        return list;
    }

    @Override
    @Transactional
    public MerchantActivityVO create(Long userId, ActivityForm form) {
        Long merchantId = resolveMerchantId(userId);
        Product p = ownedProduct(merchantId, form.getProductId());
        String type = normalizeType(form.getType());
        if ("SECKILL".equals(type)) {
            SeckillActivity a = new SeckillActivity();
            a.setTitle(form.getTitle() != null ? form.getTitle() : (p.getName() + " · 秒杀"));
            a.setProductId(p.getId());
            a.setSeckillPrice(clampPrice(form.getPrice()));
            a.setSeckillStock(clampStock(form.getStock()));
            a.setLimitPerUser(form.getLimitPerUser() == null || form.getLimitPerUser() < 1 ? 1 : form.getLimitPerUser());
            a.setStartTime(form.getStartTime());
            a.setEndTime(form.getEndTime());
            a.setStatus(1);
            a.setSource(normalizeSource(form.getSource()));
            seckillActivityMapper.insert(a);
            return toVO("SECKILL", a.getId(), a.getProductId(), p, a.getTitle(), a.getSeckillPrice(),
                    a.getSeckillStock(), a.getLimitPerUser(), a.getStartTime(), a.getEndTime(), null, 1,
                    a.getCreatedAt(), a.getSource());
        } else {
            requireDelivery(form);
            PresaleActivity a = new PresaleActivity();
            a.setTitle(form.getTitle() != null ? form.getTitle() : (p.getName() + " · 预售"));
            a.setProductId(p.getId());
            a.setPresalePrice(clampPrice(form.getPrice()));
            a.setPresaleStock(clampStock(form.getStock()));
            a.setLimitPerUser(form.getLimitPerUser() == null || form.getLimitPerUser() < 1 ? 2 : form.getLimitPerUser());
            a.setStartTime(form.getStartTime());
            a.setEndTime(form.getEndTime());
            a.setDeliveryTime(form.getDeliveryTime());
            a.setStatus(1);
            a.setSource(normalizeSource(form.getSource()));
            presaleActivityMapper.insert(a);
            return toVO("PRESALE", a.getId(), a.getProductId(), p, a.getTitle(), a.getPresalePrice(),
                    a.getPresaleStock(), a.getLimitPerUser(), a.getStartTime(), a.getEndTime(), a.getDeliveryTime(), 1,
                    a.getCreatedAt(), a.getSource());
        }
    }

    @Override
    @Transactional
    public MerchantActivityVO update(Long userId, Long id, ActivityForm form) {
        Long merchantId = resolveMerchantId(userId);
        String type = normalizeType(form.getType());
        if ("SECKILL".equals(type)) {
            SeckillActivity a = seckillActivityMapper.selectById(id);
            ownedActivity(merchantId, a, "秒杀");
            if (form.getTitle() != null) {
                a.setTitle(form.getTitle());
            }
            if (form.getPrice() != null) {
                a.setSeckillPrice(clampPrice(form.getPrice()));
            }
            if (form.getStock() != null) {
                a.setSeckillStock(clampStock(form.getStock()));
            }
            if (form.getLimitPerUser() != null) {
                a.setLimitPerUser(form.getLimitPerUser());
            }
            if (form.getStartTime() != null) {
                a.setStartTime(form.getStartTime());
            }
            if (form.getEndTime() != null) {
                a.setEndTime(form.getEndTime());
            }
            seckillActivityMapper.updateById(a);
            Product p = productMapper.selectById(a.getProductId());
            return toVO("SECKILL", a.getId(), a.getProductId(), p, a.getTitle(), a.getSeckillPrice(),
                    a.getSeckillStock(), a.getLimitPerUser(), a.getStartTime(), a.getEndTime(), null, a.getStatus(),
                    a.getCreatedAt(), a.getSource());
        } else {
            PresaleActivity a = presaleActivityMapper.selectById(id);
            ownedActivity(merchantId, a, "预售");
            if (form.getTitle() != null) {
                a.setTitle(form.getTitle());
            }
            if (form.getPrice() != null) {
                a.setPresalePrice(clampPrice(form.getPrice()));
            }
            if (form.getStock() != null) {
                a.setPresaleStock(clampStock(form.getStock()));
            }
            if (form.getLimitPerUser() != null) {
                a.setLimitPerUser(form.getLimitPerUser());
            }
            if (form.getStartTime() != null) {
                a.setStartTime(form.getStartTime());
            }
            if (form.getEndTime() != null) {
                a.setEndTime(form.getEndTime());
            }
            if (form.getDeliveryTime() != null) {
                a.setDeliveryTime(form.getDeliveryTime());
            }
            presaleActivityMapper.updateById(a);
            Product p = productMapper.selectById(a.getProductId());
            return toVO("PRESALE", a.getId(), a.getProductId(), p, a.getTitle(), a.getPresalePrice(),
                    a.getPresaleStock(), a.getLimitPerUser(), a.getStartTime(), a.getEndTime(), a.getDeliveryTime(), a.getStatus(),
                    a.getCreatedAt(), a.getSource());
        }
    }

    @Override
    @Transactional
    public void remove(Long userId, Long id, String type) {
        Long merchantId = resolveMerchantId(userId);
        String t = normalizeType(type);
        if ("SECKILL".equals(t)) {
            SeckillActivity a = seckillActivityMapper.selectById(id);
            ownedActivity(merchantId, a, "秒杀");
            a.setStatus(0);
            seckillActivityMapper.updateById(a);
        } else {
            PresaleActivity a = presaleActivityMapper.selectById(id);
            ownedActivity(merchantId, a, "预售");
            a.setStatus(0);
            presaleActivityMapper.updateById(a);
        }
    }

    // ==================== 归属校验 ====================

    /**
     * 活动来源归一化：留空即视为商家自建（NULL），非空只认 {@code solar-term}（节气推荐采纳）。
     *
     * <p>取值域在边界就拒（同报损原因码 {@code LossReasons} 的做法），不静默收下单——
     * 「我的活动」的节气角标与 SOLAR 筛选按字面量比对，放开自定义串等于让前端角标失去含义，
     * 也让「来源」这一列再也统计不出东西。两侧（Java / 演示镜像）用同一句话、同一套取值。</p>
     */
    private String normalizeSource(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim();
        if (v.isEmpty()) {
            return null;
        }
        if (!SOLAR_TERM.equals(v)) {
            throw new BizException("活动来源仅支持 " + SOLAR_TERM + "（节气推荐采纳），自建活动请留空");
        }
        return v;
    }

    private Product ownedProduct(Long merchantId, Long productId) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            throw new BizException("商品不存在");
        }
        if (!merchantId.equals(p.getMerchantId())) {
            throw new BizException("无权操作非本店商品");
        }
        return p;
    }

    private void ownedActivity(Long merchantId, Object activity, String label) {
        if (activity == null) {
            throw new BizException(label + "活动不存在");
        }
        Long productId;
        if (activity instanceof SeckillActivity s) {
            productId = s.getProductId();
        } else if (activity instanceof PresaleActivity p) {
            productId = p.getProductId();
        } else {
            throw new BizException("活动类型有误");
        }
        Product p = productMapper.selectById(productId);
        if (p == null || !merchantId.equals(p.getMerchantId())) {
            throw new BizException("无权操作该" + label + "活动");
        }
    }

    private String normalizeType(String type) {
        if (type == null) {
            throw new BizException("活动类型不能为空");
        }
        String t = type.trim().toUpperCase();
        if (!t.equals("SECKILL") && !t.equals("PRESALE")) {
            throw new BizException("活动类型仅支持 SECKILL / PRESALE");
        }
        return t;
    }

    private void requireDelivery(ActivityForm form) {
        if (form.getDeliveryTime() == null) {
            throw new BizException("预售活动必须填写发货时间");
        }
    }

    private BigDecimal clampPrice(BigDecimal price) {
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("活动价必须大于 0");
        }
        return price.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private int clampStock(Integer stock) {
        if (stock == null || stock < 0) {
            throw new BizException("活动库存不能为负");
        }
        return stock;
    }

    // ==================== 组装 VO ====================

    private MerchantActivityVO toVO(String type, Long id, Long productId, Product p,
                                    String title, BigDecimal price, Integer stock, Integer limitPerUser,
                                    LocalDateTime start, LocalDateTime end, LocalDateTime delivery,
                                    Integer status, LocalDateTime createdAt, String source) {
        MerchantActivityVO vo = new MerchantActivityVO();
        vo.setId(id);
        vo.setType(type);
        vo.setProductId(productId);
        if (p != null) {
            vo.setProductName(p.getName());
            vo.setProductImage(p.getMainImage());
        }
        vo.setTitle(title);
        vo.setPrice(price);
        vo.setStock(stock);
        vo.setLimitPerUser(limitPerUser);
        vo.setStartTime(start);
        vo.setEndTime(end);
        vo.setDeliveryTime(delivery);
        vo.setStatus(status);
        vo.setActivityStatus(status != null && status == 0 ? "DISABLED" : activityStatusOf(start, end));
        vo.setSource(source);
        vo.setCreatedAt(createdAt);
        return vo;
    }

    private String activityStatusOf(LocalDateTime start, LocalDateTime end) {
        LocalDateTime now = LocalDateTime.now();
        if (start != null && now.isBefore(start)) {
            return "UPCOMING";
        }
        if (end != null && now.isAfter(end)) {
            return "ENDED";
        }
        return "ONGOING";
    }

    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m.getId();
    }
}
