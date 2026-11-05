package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.CartItemVO;
import com.fresh.entity.CartItem;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.CartService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class CartServiceImpl implements CartService {

    @Autowired
    private CartItemMapper cartItemMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private PresaleActivityMapper presaleActivityMapper;

    @Autowired
    private DiscountReminderMapper discountReminderMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Override
    public List<CartItemVO> listByUser(Long userId) {
        List<CartItem> items = cartItemMapper.selectList(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, userId)
                .orderByDesc(CartItem::getUpdatedAt));
        if (items.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = items.stream().map(CartItem::getProductId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        Map<Long, DiscountReminder> discountMap = activeDiscounts(productIds);
        // 店铺名一次性批量查询，避免逐条 N+1
        Map<Long, String> merchantNameMap = merchantNameMap(productMap.values());

        return items.stream().map(item -> {
            Product p = productMap.get(item.getProductId());
            CartItemVO vo = new CartItemVO();
            vo.setId(item.getId());
            vo.setProductId(item.getProductId());
            vo.setQuantity(item.getQuantity());
            vo.setChecked(item.getChecked());
            if (p == null) {
                // 商品已物理删除的脏数据：标记为失效，前端单独展示，不计入结算（不再静默丢弃）
                vo.setName("已失效商品");
                vo.setInvalid(true);
                vo.setInvalidReason("商品已下架或已删除");
                vo.setChecked(0);
                vo.setSubtotal(BigDecimal.ZERO);
                return vo;
            }
            // R-08 口径说明：购物车展示「活动折后价」（限时折扣提醒价，与商品列表一致）；
            // 会员折扣在结算试算（PromotionService.calculate）时按行叠加，不在购物车重复计算——
            // 购物车小计 ≠ 最终支付额属预期，前端结算页明示「会员价结算时另享折扣」。
            DiscountReminder discount = discountMap.get(p.getId());
            BigDecimal price = discount != null ? discount.getDiscountPrice() : p.getPrice();
            vo.setName(p.getName());
            vo.setSubtitle(p.getSubtitle());
            vo.setMainImage(p.getMainImage());
            vo.setMerchantId(p.getMerchantId());
            vo.setMerchantName(merchantNameMap.get(p.getMerchantId()));
            vo.setPrice(price);
            vo.setOriginalPrice(p.getOriginalPrice());
            vo.setDiscountPrice(discount != null ? discount.getDiscountPrice() : null);
            vo.setUnit(p.getUnit());
            vo.setStock(p.getStock());
            vo.setFreshnessLevel(p.getFreshnessLevel());
            vo.setColdChainRequired(p.getColdChainRequired());
            vo.setSubtotal(price.multiply(BigDecimal.valueOf(item.getQuantity())));
            // 失效校验：下架 / 售罄 / 库存不足 —— 标记但不丢弃，前端可提示并清理
            if (!Integer.valueOf(1).equals(p.getStatus())) {
                vo.setInvalid(true);
                vo.setInvalidReason("商品已下架");
                vo.setChecked(0);
                vo.setSubtotal(BigDecimal.ZERO);
            } else if (p.getStock() == null || p.getStock() <= 0) {
                vo.setInvalid(true);
                vo.setInvalidReason("商品已售罄");
                vo.setChecked(0);
                vo.setSubtotal(BigDecimal.ZERO);
            } else if (item.getQuantity() > p.getStock()) {
                vo.setInvalid(true);
                vo.setInvalidReason("库存不足，仅剩 " + p.getStock() + " 件");
                vo.setChecked(0);
                vo.setSubtotal(BigDecimal.ZERO);
            }
            return vo;
        }).toList();
    }

    @Override
    public void add(Long userId, Long productId, Integer quantity) {
        Product product = productMapper.selectById(productId);
        if (product == null || !Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException("商品不存在或已下架");
        }
        // 预售中的商品禁止加购：须走「产地预售」预约流程（与下单口径一致）
        Long presaleCount = presaleActivityMapper.selectCount(new LambdaQueryWrapper<PresaleActivity>()
                .eq(PresaleActivity::getProductId, productId)
                .gt(PresaleActivity::getEndTime, LocalDateTime.now()));
        if (presaleCount != null && presaleCount > 0) {
            throw new BizException("「" + product.getName() + "」正在预售中，请前往「产地预售」频道预约购买");
        }
        if (product.getStock() == null || product.getStock() <= 0) {
            throw new BizException("商品已售罄");
        }
        // 购物车允许跨店铺：下单时按 merchantId 拆分为多张子单，由 order_group 合单支付。
        CartItem exist = cartItemMapper.selectOne(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, userId)
                .eq(CartItem::getProductId, productId)
                .last("limit 1"));
        int qty = quantity == null || quantity < 1 ? 1 : quantity;
        if (exist != null) {
            // 原子累加并封顶库存：读-改-写（exist.getQuantity() + qty）在并发下会丢失更新，
            // 且 uk_user_product 唯一键会使后到者撞键。改为 SQL 层 LEAST(quantity+qty, stock)。
            cartItemMapper.update(null, new LambdaUpdateWrapper<CartItem>()
                    .eq(CartItem::getId, exist.getId())
                    .setSql("quantity = LEAST(quantity + " + qty + ", " + product.getStock() + ")"));
        } else {
            CartItem item = new CartItem();
            item.setUserId(userId);
            item.setProductId(productId);
            item.setQuantity(Math.min(qty, product.getStock()));
            item.setChecked(1);
            try {
                cartItemMapper.insert(item);
            } catch (DuplicateKeyException e) {
                // 并发首次加购：两个请求都查到「不存在」，后到者撞 uk_user_product 唯一键。
                // 这里不能把异常抛给全局处理器（会被转成 400「提交内容…」），
                // 而是走与「已存在」分支相同的原子累加，保证并发结果等于各次加购之和。
                cartItemMapper.update(null, new LambdaUpdateWrapper<CartItem>()
                        .eq(CartItem::getUserId, userId)
                        .eq(CartItem::getProductId, productId)
                        .setSql("quantity = LEAST(quantity + " + qty + ", " + product.getStock() + ")"));
            }
        }
    }

    @Override
    public void update(Long userId, Long cartItemId, Integer quantity, Integer checked) {
        CartItem item = cartItemMapper.selectById(cartItemId);
        if (item == null || !item.getUserId().equals(userId)) {
            throw new BizException("购物车条目不存在");
        }
        if (quantity != null) {
            Product product = productMapper.selectById(item.getProductId());
            if (quantity < 1) {
                throw new BizException("数量不能小于 1");
            }
            if (product != null && quantity > product.getStock()) {
                throw new BizException("超出商品库存（当前库存 " + product.getStock() + "）");
            }
        }
        LambdaUpdateWrapper<CartItem> wrapper = new LambdaUpdateWrapper<>();
        wrapper.eq(CartItem::getId, cartItemId).eq(CartItem::getUserId, userId);
        if (quantity != null) {
            wrapper.set(CartItem::getQuantity, quantity);
        }
        if (checked != null) {
            wrapper.set(CartItem::getChecked, checked);
        }
        cartItemMapper.update(null, wrapper);
    }

    @Override
    public void remove(Long userId, Long cartItemId) {
        cartItemMapper.delete(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getId, cartItemId)
                .eq(CartItem::getUserId, userId));
    }

    /** 批量查询商品所属店铺名称：merchantId → shopName（无店铺时返回空 Map） */
    private Map<Long, String> merchantNameMap(java.util.Collection<Product> products) {
        java.util.List<Long> merchantIds = products.stream()
                .map(Product::getMerchantId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (merchantIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return merchantMapper.selectBatchIds(merchantIds).stream()
                .filter(m -> m.getShopName() != null)
                .collect(Collectors.toMap(Merchant::getId, Merchant::getShopName, (a, b) -> a));
    }

    private Map<Long, DiscountReminder> activeDiscounts(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return discountReminderMapper.selectList(new LambdaQueryWrapper<DiscountReminder>()
                        .in(DiscountReminder::getProductId, productIds)
                        .eq(DiscountReminder::getStatus, 1)
                        .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                        .gt(DiscountReminder::getEndTime, LocalDateTime.now()))
                .stream().collect(Collectors.toMap(DiscountReminder::getProductId,
                        Function.identity(), (a, b) -> a));
    }
}
