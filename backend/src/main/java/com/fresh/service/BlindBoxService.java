package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.BlindBoxForm;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;
import com.fresh.entity.BlindBox;
import com.fresh.entity.BlindBoxItem;
import com.fresh.entity.Category;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.mapper.BlindBoxItemMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 惜食盲盒：把临期商品打包成固定低价出售（内容购买前隐藏，买后才在订单中揭晓），
 * 是损耗治理闭环的用户侧新形态——比逐件打折更容易消化「动销差的临期组合」。
 */
@Service
public class BlindBoxService {

    @Autowired
    private BlindBoxMapper blindBoxMapper;
    @Autowired
    private BlindBoxItemMapper blindBoxItemMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PresaleActivityMapper presaleActivityMapper;

    /** 公开列表：在售且有库存，不下发内含商品明细 */
    public List<Map<String, Object>> publicList() {
        List<BlindBox> boxes = blindBoxMapper.selectList(new LambdaQueryWrapper<BlindBox>()
                .eq(BlindBox::getStatus, 1).gt(BlindBox::getStock, 0)
                .orderByDesc(BlindBox::getCreatedAt));
        List<Map<String, Object>> list = new ArrayList<>();
        for (BlindBox b : boxes) {
            list.add(publicVO(b));
        }
        return list;
    }

    public Map<String, Object> publicDetail(Long id) {
        BlindBox b = blindBoxMapper.selectById(id);
        if (b == null || !Integer.valueOf(1).equals(b.getStatus())) {
            throw new BizException("盲盒不存在或已下架");
        }
        return publicVO(b);
    }

    /** 商家自己的盲盒列表（含内含商品明细，供管理页编辑参考） */
    public List<Map<String, Object>> merchantList(Long userId) {
        Long merchantId = merchantIdOf(userId);
        List<BlindBox> boxes = blindBoxMapper.selectList(new LambdaQueryWrapper<BlindBox>()
                .eq(BlindBox::getMerchantId, merchantId).orderByDesc(BlindBox::getId));
        List<Map<String, Object>> list = new ArrayList<>();
        for (BlindBox b : boxes) {
            Map<String, Object> vo = publicVO(b);
            vo.put("status", b.getStatus());
            vo.put("items", itemsOf(b.getId()));
            list.add(vo);
        }
        return list;
    }

    @Transactional
    public Map<String, Object> create(Long userId, BlindBoxForm form) {
        Long merchantId = merchantIdOf(userId);
        Set<Long> productIds = new LinkedHashSet<>();
        for (BlindBoxForm.Item it : form.getItems()) {
            productIds.add(it.getProductId());
        }
        Map<Long, Product> products = new HashMap<>();
        for (Product p : productMapper.selectBatchIds(productIds)) {
            products.put(p.getId(), p);
        }
        BigDecimal originalTotal = BigDecimal.ZERO;
        List<BlindBoxItem> items = new ArrayList<>();
        Map<Long, Integer> qtyByProduct = new LinkedHashMap<>();
        String cover = form.getCoverImage();
        for (BlindBoxForm.Item it : form.getItems()) {
            Product p = products.get(it.getProductId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus()) || !Objects.equals(p.getMerchantId(), merchantId)) {
                throw new BizException("盲盒内有商品不存在、已下架或不属于本店");
            }
            // 预售中的商品普通下单会被拦截（业务规则），放进盲盒会导致「能建不能买」，创建期即拒绝
            java.time.LocalDateTime nowTs = java.time.LocalDateTime.now();
            Long presaleCount = presaleActivityMapper.selectCount(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.fresh.entity.PresaleActivity>()
                            .eq(com.fresh.entity.PresaleActivity::getProductId, p.getId())
                            .eq(com.fresh.entity.PresaleActivity::getStatus, 1)
                            .le(com.fresh.entity.PresaleActivity::getStartTime, nowTs)
                            .ge(com.fresh.entity.PresaleActivity::getEndTime, nowTs));
            if (presaleCount != null && presaleCount > 0) {
                throw new BizException("「" + p.getName() + "」正在预售中，不能放进盲盒");
            }
            int qty = it.getQuantity() == null ? 1 : it.getQuantity();
            BlindBoxItem item = new BlindBoxItem();
            item.setProductId(p.getId());
            item.setProductName(p.getName());
            item.setPrice(p.getPrice());
            item.setQuantity(qty);
            items.add(item);
            originalTotal = originalTotal.add(p.getPrice().multiply(BigDecimal.valueOf(qty)));
            qtyByProduct.merge(p.getId(), qty, Integer::sum);
            if (cover == null || cover.trim().isEmpty()) {
                cover = p.getMainImage();
            }
        }
        // 多行同一商品累计后校验库存：防止「承诺件数 > 实际库存」的死盒
        for (Map.Entry<Long, Integer> e : qtyByProduct.entrySet()) {
            Product p = products.get(e.getKey());
            int stock = p.getStock() == null ? 0 : p.getStock();
            if (stock < e.getValue()) {
                throw new BizException("「" + p.getName() + "」库存不足（需 " + e.getValue()
                        + " 件，现 " + stock + " 件）");
            }
        }
        originalTotal = originalTotal.setScale(2, RoundingMode.HALF_UP);
        if (form.getPrice().compareTo(originalTotal) >= 0) {
            throw new BizException("盲盒价需低于内含商品原价合计 ¥" + originalTotal.toPlainString());
        }

        BlindBox box = new BlindBox();
        box.setMerchantId(merchantId);
        box.setTitle(form.getTitle().trim());
        box.setDescription(form.getDescription());
        box.setPrice(form.getPrice().setScale(2, RoundingMode.HALF_UP));
        box.setOriginalTotal(originalTotal);
        box.setStock(form.getStock());
        box.setCoverImage(cover);
        box.setStatus(1);
        box.setCreatedAt(LocalDateTime.now());
        box.setUpdatedAt(LocalDateTime.now());
        blindBoxMapper.insert(box);
        for (BlindBoxItem item : items) {
            item.setBoxId(box.getId());
            blindBoxItemMapper.insert(item);
        }
        Map<String, Object> vo = publicVO(box);
        vo.put("status", box.getStatus());
        vo.put("items", itemsOf(box.getId()));
        return vo;
    }

    @Transactional
    public Map<String, Object> updateStatus(Long userId, Long id, Integer status) {
        Long merchantId = merchantIdOf(userId);
        BlindBox box = blindBoxMapper.selectById(id);
        if (box == null || !Objects.equals(box.getMerchantId(), merchantId)) {
            throw new BizException("盲盒不存在");
        }
        int s = Integer.valueOf(0).equals(status) ? 0 : 1;
        box.setStatus(s);
        box.setUpdatedAt(LocalDateTime.now());
        blindBoxMapper.updateById(box);
        Map<String, Object> vo = publicVO(box);
        vo.put("status", s);
        return vo;
    }

    /**
     * 购买盲盒：扣盲盒库存（CAS 防超卖）→ 按原价占比分摊盲盒价生成订单行 →
     * 走标准下单链路（库存/支付/履约/售后全部复用）。取消/超时由 ParticipationCleaner 回补库存。
     */
    @Transactional
    public Map<String, Object> buy(Long userId, Long id, Long addressId) {
        BlindBox box = blindBoxMapper.selectById(id);
        if (box == null || !Integer.valueOf(1).equals(box.getStatus())) {
            throw new BizException("盲盒不存在或已下架");
        }
        List<BlindBoxItem> preItems = blindBoxItemMapper.selectList(new LambdaQueryWrapper<BlindBoxItem>()
                .eq(BlindBoxItem::getBoxId, id));
        Map<Long, Integer> needByProduct = new LinkedHashMap<>();
        for (BlindBoxItem it : preItems) {
            needByProduct.merge(it.getProductId(), it.getQuantity() == null ? 0 : it.getQuantity(), Integer::sum);
        }
        for (Map.Entry<Long, Integer> e : needByProduct.entrySet()) {
            Product prod = productMapper.selectById(e.getKey());
            int stock = prod == null || prod.getStock() == null ? 0 : prod.getStock();
            if (prod == null || prod.getStatus() == null || prod.getStatus() != 1) {
                throw new BizException("盲盒内有商品已失效，请联系商家");
            }
            if (stock < e.getValue()) {
                throw new BizException("「" + prod.getName() + "」库存不足（需 " + e.getValue()
                        + " 件，现 " + stock + " 件）");
            }
        }
        int rows = blindBoxMapper.update(null, new LambdaUpdateWrapper<BlindBox>()
                .eq(BlindBox::getId, id).ge(BlindBox::getStock, 1)
                .setSql("stock = stock - 1"));
        if (rows == 0) {
            throw new BizException("盲盒已抢光，看看别的吧");
        }
        List<BlindBoxItem> items = blindBoxItemMapper.selectList(new LambdaQueryWrapper<BlindBoxItem>()
                .eq(BlindBoxItem::getBoxId, id).orderByAsc(BlindBoxItem::getId));
        if (items.isEmpty()) {
            throw new BizException("盲盒内容缺失，请联系商家");
        }
        BigDecimal allocated = BigDecimal.ZERO;
        List<OrderLine> lines = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            BlindBoxItem it = items.get(i);
            BigDecimal row = it.getPrice().multiply(BigDecimal.valueOf(it.getQuantity()));
            BigDecimal part;
            if (i == items.size() - 1) {
                part = box.getPrice().subtract(allocated);
            } else {
                part = row.multiply(box.getPrice())
                        .divide(box.getOriginalTotal(), 2, RoundingMode.DOWN);
                allocated = allocated.add(part);
            }
            BigDecimal unit = part.divide(BigDecimal.valueOf(it.getQuantity()), 2, RoundingMode.DOWN);
            lines.add(new OrderLine(it.getProductId(), it.getQuantity(), unit));
        }
        OrderVO order = orderService.createFromLines(userId, addressId, lines,
                "惜食盲盒：" + box.getTitle() + " [BLIND_BOX:" + box.getId() + "]");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", order.getOrderNo());
        data.put("boxId", box.getId());
        data.put("title", box.getTitle());
        data.put("price", box.getPrice());
        return data;
    }

    /** 公开 VO：不含内含商品明细，只给件数与品类提示（盲盒语义） */
    private Map<String, Object> publicVO(BlindBox b) {
        List<Map<String, Object>> items = itemsOf(b.getId());
        Set<String> cats = new LinkedHashSet<>();
        for (Map<String, Object> it : items) {
            Long pid = ((Number) it.get("productId")).longValue();
            Product p = productMapper.selectById(pid);
            if (p != null && p.getCategoryId() != null) {
                Category c = categoryMapper.selectById(p.getCategoryId());
                if (c != null) {
                    cats.add(c.getName());
                }
            }
            if (cats.size() >= 3) {
                break;
            }
        }
        BigDecimal savePercent = BigDecimal.ONE
                .subtract(b.getPrice().divide(b.getOriginalTotal(), 4, RoundingMode.HALF_UP))
                .multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP);
        Merchant m = merchantMapper.selectById(b.getMerchantId());
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", b.getId());
        vo.put("title", b.getTitle());
        vo.put("description", b.getDescription());
        vo.put("price", b.getPrice());
        vo.put("originalTotal", b.getOriginalTotal());
        vo.put("savePercent", savePercent);
        vo.put("stock", b.getStock());
        vo.put("soldOut", b.getStock() == null || b.getStock() <= 0);
        vo.put("coverImage", b.getCoverImage());
        vo.put("itemCount", items.stream().mapToInt(x -> ((Number) x.get("quantity")).intValue()).sum());
        vo.put("categoryHints", new ArrayList<>(cats));
        vo.put("merchantName", m == null ? null : m.getShopName());
        return vo;
    }

    private List<Map<String, Object>> itemsOf(Long boxId) {
        List<BlindBoxItem> items = blindBoxItemMapper.selectList(new LambdaQueryWrapper<BlindBoxItem>()
                .eq(BlindBoxItem::getBoxId, boxId).orderByAsc(BlindBoxItem::getId));
        List<Map<String, Object>> list = new ArrayList<>();
        for (BlindBoxItem it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("productId", it.getProductId());
            m.put("productName", it.getProductName());
            m.put("price", it.getPrice());
            m.put("quantity", it.getQuantity());
            list.add(m);
        }
        return list;
    }

    /**
     * 商家侧三个入口（列表 / 创建 / 上下架）共用的归属解析。
     * 必须校验审核状态：只查「名下有商家记录」的话，入驻中（PENDING）或被驳回的账号
     * 就能建盒上架售卖，而同一账号打商家中心其它接口会被拦（ColdChainController#resolveMerchant
     * 等 6 处都查 APPROVED）——同一角色两套门，等于没有门。镜像同规则见 routes/blind-box.js。
     */
    private Long merchantIdOf(Long userId) {
        Merchant m = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("请先完成商家入驻");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m.getId();
    }
}
