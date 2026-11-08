package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.SimpleCache;
import com.fresh.dto.CartCrossSellItemVO;
import com.fresh.dto.CartCrossSellVO;
import com.fresh.dto.ProductDetailVO;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;
import com.fresh.dto.TemperaturePointVO;
import com.fresh.dto.ProductSpecVO;
import com.fresh.entity.CartItem;
import com.fresh.entity.Category;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ProductSpecMapper;
import com.fresh.service.BehaviorService;
import com.fresh.service.CollaborativeFilteringService;
import com.fresh.service.ProductService;
import com.fresh.service.SearchSynonyms;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ProductServiceImpl implements ProductService {

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private ProductSpecMapper productSpecMapper;

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private DiscountReminderMapper discountReminderMapper;

    @Autowired
    private CartItemMapper cartItemMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    @Autowired
    private SimpleCache cache;

    @Autowired
    private BehaviorService behaviorService;
    @Autowired
    private com.fresh.service.NotificationService notificationService;

    @Autowired
    private CollaborativeFilteringService collaborativeFilteringService;

    @Autowired
    private com.fresh.service.ColdChainService coldChainService;

    /** 冷启动扶持：商家入驻 ≤ 该天数视为「新店」，推荐加权 + 前端角标 */
    @org.springframework.beans.factory.annotation.Value("${merchant.new-boost.days:7}")
    private int newBoostDays;

    /** 热销榜缓存 key 前缀（商品写操作后统一失效） */
    private static final String HOT_CACHE_PREFIX = "product:hot:";
    private static final String DETAIL_CACHE_PREFIX = "product:detail:";
    private static final String RECOMMEND_CACHE_PREFIX = "recommend:";
    /** 不存在的商品用墓碑对象占位，60s 内不再回源（防缓存穿透） */
    private static final ProductDetailVO MISSING_DETAIL = new ProductDetailVO();

    @Override
    public List<TemperaturePointVO> coldChainRecords(Long productId, int limit) {
        Product p = productMapper.selectById(productId);
        if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
            throw new BizException("商品不存在或已下架");
        }
        if (!Integer.valueOf(1).equals(p.getColdChainRequired())) {
            return List.of();
        }
        // recent 返回按时间倒序的前 N 条，C 端曲线需要时间正序
        List<com.fresh.entity.TemperatureRecord> records = coldChainService.recent(productId, limit);
        java.util.Collections.reverse(records);
        return records.stream().map(r -> {
            TemperaturePointVO vo = new TemperaturePointVO();
            vo.setId(r.getId());
            vo.setZone(r.getZone());
            vo.setTemp(r.getTemp());
            vo.setStatus(r.getStatus());
            vo.setRecordedAt(r.getRecordedAt());
            double[] bounds = ColdChainServiceImpl.ZONE_BOUNDS.get(r.getZone());
            if (bounds != null) {
                double temp = r.getTemp() == null ? 0 : r.getTemp().doubleValue();
                vo.setZoneMin(bounds[0]);
                vo.setZoneMax(bounds[1]);
                vo.setCompliant(!"WARN".equals(r.getStatus()) && temp >= bounds[0] && temp <= bounds[1]);
            } else {
                vo.setCompliant(true);
            }
            return vo;
        }).toList();
    }

    @Override
    public void arrivalReminder(Long userId, Long productId) {
        Product p = productMapper.selectById(productId);
        if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
            throw new BizException("商品不存在或已下架");
        }
        notificationService.create(userId, "STOCK", "到货提醒已登记",
                "「" + p.getName() + "」恢复供应后将第一时间通知你。",
                "ARRIVAL:" + userId + ":" + productId, "/product/" + productId);
    }

    /** 到手价 SQL：生效临期折扣价，否则原价（与列表 VO 的展示口径一致） */
    private static final String EFFECTIVE_PRICE_SQL =
            "COALESCE((SELECT d.discount_price FROM discount_reminder d"
          + " WHERE d.product_id = product.id AND d.status = 1"
          + " AND d.start_time < NOW() AND d.end_time > NOW()"
          + " ORDER BY d.id LIMIT 1), price)";

    @Override
    public Page<ProductVO> page(ProductPageQuery query) {
        return doPage(query, true);
    }

    @Override
    public Page<ProductVO> adminPage(ProductPageQuery query) {
        return doPage(query, false);
    }

    /** 公共分页实现：onlyOnSale=true 为 C 端（强制只出上架），false 为管理端（可按 status 筛选） */
    private Page<ProductVO> doPage(ProductPageQuery query, boolean onlyOnSale) {
        // 统一钳制：与 MyBatis-Plus 分页拦截器 maxLimit 对齐，?size=99999 不能返回全量
        query.setPage(query.getPage() == null || query.getPage() < 1 ? 1 : query.getPage());
        query.setSize(query.getSize() == null || query.getSize() < 1 ? 12 : Math.min(query.getSize(), 100));

        QueryWrapper<Product> wrapper = new QueryWrapper<>();
        if (onlyOnSale) {
            wrapper.eq("status", 1); // C 端仅上架商品
        } else if (query.getStatus() != null) {
            wrapper.eq("status", query.getStatus());
        }

        if (query.getCategoryId() != null) {
            // 选中一级分类时必须包含其子类商品，否则「肉禽蛋品」会漏掉子类「牛排羊肉 / 禽蛋类」
            // 下的全部商品（与前端 mock 的过滤口径保持一致）
            List<Long> categoryIds = new ArrayList<>();
            categoryIds.add(query.getCategoryId());
            categoryMapper.selectList(new LambdaQueryWrapper<Category>()
                            .eq(Category::getParentId, query.getCategoryId()))
                    .forEach(c -> categoryIds.add(c.getId()));
            wrapper.in("category_id", categoryIds);
        }
        if (StringUtils.hasText(query.getKeyword())) {
            // 同义词扩展：用户输入「番茄」可命中「西红柿」等别名，降低搜索无结果率。
            // ≥2 字只走 FULLTEXT(nGram) 索引，不再 LIKE 全表扫；单字 ngram 不生效，退回 LIKE。
            List<String> terms = SearchSynonyms.expand(query.getKeyword().trim());
            wrapper.and(w -> {
                for (int i = 0; i < terms.size(); i++) {
                    if (i > 0) w.or();
                    String term = terms.get(i);
                    String mt = matchTerm(term);
                    if (mt.length() >= 2) {
                        w.apply("MATCH(name, subtitle) AGAINST({0} IN BOOLEAN MODE)", mt);
                    } else {
                        String esc = escapeLike(term);
                        w.like("name", esc).or().like("subtitle", esc);
                    }
                }
            });
        }
        if (StringUtils.hasText(query.getFreshnessLevel())) {
            wrapper.eq("freshness_level", query.getFreshnessLevel());
        }
        if (Boolean.TRUE.equals(query.getColdChain())) {
            wrapper.eq("cold_chain_required", 1);
        }
        // 宣传页导流进店：/products?merchant=N 只看该商家的货（与 web-preview mock 的 merchantId 过滤口径一致）
        if (query.getMerchantId() != null) {
            wrapper.eq("merchant_id", query.getMerchantId());
        }
        if (Boolean.TRUE.equals(query.getDiscount())) {
            List<Long> discountedIds = activeDiscounts().stream()
                    .map(DiscountReminder::getProductId).distinct().toList();
            if (discountedIds.isEmpty()) {
                return new Page<>(query.getPage(), query.getSize());
            }
            wrapper.in("id", discountedIds);
        }
        // D6 一人食场景：按份量标签筛选（SMALL-一人份小包装）
        if (query.getServingTag() != null && !query.getServingTag().isBlank()) {
            wrapper.eq("serving_tag", query.getServingTag().trim());
        }

        boolean hasKeyword = StringUtils.hasText(query.getKeyword());
        // 显式排序优先：只有未指定排序（或排序值未知）时关键词才走相关度排序。
        // 否则「关键词 + 销量」会退化成相关度，「关键词 + 价格/新品」虽生效但与 Mock 口径不一。
        // 管理端（onlyOnSale=false）不启用相关度排序，保证默认 id 倒序、显式排序可预期。
        String sort = query.getSort();
        boolean relevanceSort = onlyOnSale && hasKeyword && !("price_asc".equals(sort) || "price_desc".equals(sort)
                || "new".equals(sort) || "sales".equals(sort));

        // 排序全部落到 SQL：关键词按全文相关度，价格按到手价（折扣价优先），均带 id 稳定次序。
        Page<Product> page = new Page<>(query.getPage(), query.getSize());
        if (relevanceSort) {
            String matchTerm = matchTerm(query.getKeyword().trim());
            if (matchTerm.length() >= 2) {
                wrapper.last("ORDER BY MATCH(name, subtitle) AGAINST(" + mysqlLiteral(matchTerm)
                        + " IN BOOLEAN MODE) DESC, sales DESC, id DESC");
                // 含 MySQL 专有表达式，关闭 count 优化避免 jsqlparser 解析差异
                page.setOptimizeCountSql(false);
            } else {
                wrapper.orderByDesc("sales").orderByDesc("id");
            }
        } else if ("price_asc".equals(query.getSort()) || "price_desc".equals(query.getSort())) {
            boolean asc = "price_asc".equals(query.getSort());
            wrapper.last("ORDER BY " + EFFECTIVE_PRICE_SQL + (asc ? " ASC" : " DESC")
                    + ", id " + (asc ? "ASC" : "DESC"));
            page.setOptimizeCountSql(false);
        } else if ("new".equals(query.getSort())) {
            wrapper.orderByDesc("created_at").orderByDesc("id");
        } else if ("sales".equals(query.getSort())) {
            wrapper.orderByDesc("sales").orderByDesc("id");
        } else if (onlyOnSale) {
            wrapper.orderByDesc("sales").orderByDesc("id");
        } else {
            // 管理端默认按 id 倒序
            wrapper.orderByDesc("id");
        }

        Page<Product> result = productMapper.selectPage(page, wrapper);
        Page<ProductVO> voPage = toVoPage(result.getRecords(), result.getTotal(), result.getCurrent(), result.getSize());
        if (!onlyOnSale) {
            // C 端 VO 不携带上下架状态（列表只出上架），管理端按实体回填
            Map<Long, Integer> statusMap = result.getRecords().stream()
                    .collect(Collectors.toMap(Product::getId,
                            p -> p.getStatus() == null ? -1 : p.getStatus(), (a, b) -> a));
            voPage.getRecords().forEach(vo -> vo.setStatus(statusMap.get(vo.getId())));
            fillParentCategoryName(voPage.getRecords());
        }
        return voPage;
    }

    /** 在途订单口径：已支付未完成（PAID 待发货 / SHIPPED 配送中） */
    private static final List<String> IN_TRANSIT_ORDER_STATUS = List.of("PAID", "SHIPPED");

    @Override
    @org.springframework.transaction.annotation.Transactional
    public int updateStatus(Long productId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException("status 仅支持 1（上架）/ 0（下架）");
        }
        Product product = productMapper.selectById(productId);
        if (product == null) {
            throw new BizException(404, "商品不存在");
        }
        // 同一状态重复提交不写库、不清缓存，但仍在途计数照常返回
        if (!status.equals(product.getStatus())) {
            product.setStatus(status);
            product.setUpdatedAt(LocalDateTime.now());
            productMapper.updateById(product);
            cache.evictPrefix(HOT_CACHE_PREFIX);
            cache.evictPrefix(DETAIL_CACHE_PREFIX);
            cache.evictPrefix(RECOMMEND_CACHE_PREFIX);
        }
        return countInTransitOrders(productId);
    }

    /** 在途订单数：平台下架商品时提示用，不作为拒单依据 */
    private int countInTransitOrders(Long productId) {
        List<Long> orderIds = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .select(OrderItem::getOrderId)
                        .eq(OrderItem::getProductId, productId))
                .stream().map(OrderItem::getOrderId).filter(Objects::nonNull).distinct().toList();
        if (orderIds.isEmpty()) {
            return 0;
        }
        Long count = orderMapper.selectCount(new QueryWrapper<Order>()
                .in("id", orderIds)
                .in("status", IN_TRANSIT_ORDER_STATUS));
        return count == null ? 0 : count.intValue();
    }

    /** 管理端分类展示「父分类 / 子分类」；父名仅用于展示，不改变 C 端分类口径 */
    private void fillParentCategoryName(List<ProductVO> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        List<Long> categoryIds = records.stream().map(ProductVO::getCategoryId)
                .filter(Objects::nonNull).distinct().toList();
        if (categoryIds.isEmpty()) {
            return;
        }
        Map<Long, Category> categoryMap = categoryMapper.selectBatchIds(categoryIds).stream()
                .collect(Collectors.toMap(Category::getId, Function.identity(), (a, b) -> a));
        List<Long> parentIds = categoryMap.values().stream().map(Category::getParentId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> parentNames = parentIds.isEmpty() ? Collections.emptyMap()
                : categoryMapper.selectBatchIds(parentIds).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName, (a, b) -> a));
        for (ProductVO vo : records) {
            Category category = categoryMap.get(vo.getCategoryId());
            String parentName = category == null ? null : parentNames.get(category.getParentId());
            if (parentName != null && !parentName.isBlank() && vo.getCategoryName() != null) {
                vo.setCategoryName(parentName + " / " + vo.getCategoryName());
            }
        }
    }

    @Override
    public List<String> searchSuggest(String keyword) {
        List<String> candidates = SearchSynonyms.suggest(keyword);
        if (candidates.isEmpty()) {
            return candidates;
        }
        // 建议词必须能命中在售商品（与列表同一套匹配口径），否则用户点建议后仍是空结果
        return candidates.stream().filter(this::hasOnSaleProduct).toList();
    }

    /** 建议词是否能在在售商品中命中（与列表同一套口径：同义词组扩展 + FULLTEXT/LIKE） */
    private boolean hasOnSaleProduct(String term) {
        // 候选词本身可能就是别名（如「鲜奶」），列表搜索会扩展到整组；校验时同样走扩展，
        // 否则会把「能搜到结果」的建议词误判为死词
        for (String expanded : SearchSynonyms.expand(term)) {
            if (matchDirect(expanded)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchDirect(String term) {
        QueryWrapper<Product> probe = new QueryWrapper<Product>().eq("status", 1);
        String mt = matchTerm(term);
        if (mt.length() >= 2) {
            probe.apply("MATCH(name, subtitle) AGAINST({0} IN BOOLEAN MODE)", mt);
        } else {
            String esc = escapeLike(term);
            probe.and(q -> q.like("name", esc).or().like("subtitle", esc));
        }
        return productMapper.selectCount(probe) > 0;
    }

    /** FULLTEXT 布尔模式关键字清洗：仅保留字母/数字/汉字，剥离布尔运算符，避免语义与注入风险 */
    private static String matchTerm(String raw) {
        return raw == null ? "" : raw.replaceAll("[+\\-><()~*\"@]", " ")
                .replaceAll("\\s+", " ").trim();
    }

    /**
     * MySQL 字符串字面量转义：ORDER BY 里的 MATCH ... AGAINST 只能拼字面量（last 不支持参数绑定），
     * 必须把反斜杠与单引号转义，否则关键词含 ' / \ 会直接破坏 SQL 语法（搜索报“系统繁忙”）。
     */
    private static String mysqlLiteral(String raw) {
        return "'" + String.valueOf(raw).replace("\\", "\\\\").replace("'", "''") + "'";
    }

    /** 补全分类名 / 店铺名 / 生效折扣并转 VO（关键词相关性排序与常规分页共用）。 */
    private Page<ProductVO> toVoPage(List<Product> records, long total, long pageNo, long size) {
        if (records == null || records.isEmpty()) {
            return new Page<>(pageNo, size, total);
        }
        Map<Long, DiscountReminder> discountMap = activeDiscountMap(
                records.stream().map(Product::getId).toList());
        Map<Long, String> categoryNames = categoryNames(
                records.stream().map(Product::getCategoryId).distinct().toList());
        Map<Long, String> merchantNames = merchantNames(
                records.stream().map(Product::getMerchantId).distinct().toList());
        Set<Long> newMerchants = newMerchantIds(
                records.stream().map(Product::getMerchantId).distinct().toList());
        Page<ProductVO> voPage = new Page<>(pageNo, size, total);
        voPage.setRecords(records.stream()
                .map(p -> toVO(p, discountMap.get(p.getId()),
                        categoryNames.get(p.getCategoryId()),
                        merchantNames.get(p.getMerchantId()),
                        newMerchants.contains(p.getMerchantId())))
                .toList());
        return voPage;
    }

    @Override
    public ProductDetailVO detail(Long id) {
        return detail(id, null);
    }

    @Override
    public ProductDetailVO detail(Long id, Long specId) {
        // 详情页为高频读，缓存静态装配结果（描述/图片/分类名/店铺名/相关推荐等）；
        // 价格、折扣、库存、上下架、店铺审核、规格每次实时读库，活动开始/结束与跨实例改价立即生效。
        ProductDetailVO vo = cache.get(DETAIL_CACHE_PREFIX + id, 60_000L, () -> loadDetail(id));
        if (vo == null || vo == MISSING_DETAIL) {
            throw new BizException(404, "商品不存在");
        }

        Product live = productMapper.selectOne(new QueryWrapper<Product>()
                .select("id", "stock", "status", "merchant_id", "price", "original_price", "sales")
                .eq("id", id));
        if (live == null) {
            // 其他实例/管理端已删除该商品：清掉本机静态缓存，避免继续返回旧详情
            cache.evict(DETAIL_CACHE_PREFIX + id);
            throw new BizException(404, "商品不存在");
        }
        DiscountReminder discount = activeDiscount(id);
        vo.setPrice(discount != null ? discount.getDiscountPrice() : live.getPrice());
        vo.setOriginalPrice(live.getOriginalPrice());
        vo.setDiscountPrice(discount != null ? discount.getDiscountPrice() : null);
        vo.setDiscountRate(discount != null ? discount.getDiscountRate() : null);
        vo.setStock(live.getStock());
        vo.setStatus(live.getStatus());
        vo.setSales(live.getSales());
        if (live.getMerchantId() != null) {
            vo.setMerchantId(live.getMerchantId());
        }
        vo.setSpecs(loadSpecs(id));

        Merchant merchant = vo.getMerchantId() == null
                ? null : merchantMapper.selectById(vo.getMerchantId());
        vo.setMerchantAuditStatus(merchant == null ? null : merchant.getAuditStatus());
        boolean onShelf = Integer.valueOf(1).equals(vo.getStatus());
        // 存量商品可能没有商家记录：merchant 为空时沿用原口径，不因数据缺失误伤
        boolean merchantApproved = merchant == null || "APPROVED".equals(merchant.getAuditStatus());
        boolean purchasable = onShelf && merchantApproved;
        vo.setPurchasable(purchasable);
        vo.setUnavailableReason(!onShelf
                ? "商品已下架，仅支持查看历史信息"
                : (merchantApproved ? null : "店铺未通过平台审核，商品暂不可购买"));
        if (vo.getSpecs() != null) {
            vo.getSpecs().forEach(s ->
                    s.setAvailable(purchasable && Integer.valueOf(1).equals(s.getStatus())));
        }

        // 指定规格校验：失效/不属于该商品时明确拒绝（409），绝不回落商品基础价
        if (specId != null) {
            ProductSpecVO target = vo.getSpecs() == null ? null : vo.getSpecs().stream()
                    .filter(s -> Objects.equals(s.getId(), specId))
                    .findFirst().orElse(null);
            if (target == null || !Objects.equals(target.getProductId(), id)
                    || !Integer.valueOf(1).equals(target.getStatus())) {
                throw new BizException(409, "规格不存在或已下架");
            }
            if (!purchasable) {
                throw new BizException(409, vo.getUnavailableReason());
            }
        }
        return vo;
    }

    /** 生效中的临期/动态折扣（含时间窗），供详情实时叠加 */
    private DiscountReminder activeDiscount(Long productId) {
        return discountReminderMapper.selectOne(new LambdaQueryWrapper<DiscountReminder>()
                .eq(DiscountReminder::getProductId, productId)
                .eq(DiscountReminder::getStatus, 1)
                .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                .gt(DiscountReminder::getEndTime, LocalDateTime.now())
                // 多条生效折扣时固定取最早一条，与列表 activeDiscountMap / EFFECTIVE_PRICE_SQL 一致
                .orderByAsc(DiscountReminder::getId)
                .last("limit 1"));
    }

    /** 规格列表：改动频率低但影响价格，每次随详情实时读取，跨实例也不会显示旧规格价 */
    private List<ProductSpecVO> loadSpecs(Long productId) {
        List<com.fresh.entity.ProductSpec> specs = productSpecMapper.selectList(
                new LambdaQueryWrapper<com.fresh.entity.ProductSpec>()
                        .eq(com.fresh.entity.ProductSpec::getProductId, productId)
                        .orderByAsc(com.fresh.entity.ProductSpec::getSort)
                        .orderByAsc(com.fresh.entity.ProductSpec::getId));
        return specs.stream().map(s -> {
            ProductSpecVO sv = new ProductSpecVO();
            sv.setId(s.getId());
            sv.setProductId(s.getProductId());
            sv.setSpecName(s.getSpecName());
            sv.setSpecAttrs(s.getSpecAttrs());
            sv.setSpecWeight(s.getSpecWeight());
            sv.setPrice(s.getPrice());
            sv.setOriginalPrice(s.getOriginalPrice());
            sv.setStatus(s.getStatus());
            sv.setSort(s.getSort());
            sv.setAvailable(Integer.valueOf(1).equals(s.getStatus()));
            return sv;
        }).toList();
    }

    @Override
    public java.util.Map<String, Object> scan(String code) {
        String c = code == null ? "" : code.trim();
        // 条码规则：69 + 8 位商品号 + Luhn 校验位（与镜像同源）
        if (c.length() != 11 || !c.startsWith("69") || !c.chars().allMatch(Character::isDigit) || !luhnValid(c)) {
            throw new BizException("条码无效，请扫描商品包装上的条码");
        }
        long productId;
        try {
            productId = Long.parseLong(c.substring(2, 10));
        } catch (NumberFormatException e) {
            throw new BizException("条码无效，请扫描商品包装上的条码");
        }
        Product product = productMapper.selectById(productId);
        if (product == null) {
            throw new BizException("未找到该商品，可能不在本店销售");
        }
        if (!Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException("该商品已下架");
        }
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("id", product.getId());
        data.put("name", product.getName());
        data.put("mainImage", product.getMainImage());
        data.put("price", product.getPrice());
        data.put("originalPrice", product.getOriginalPrice());
        data.put("unit", product.getUnit());
        data.put("stock", product.getStock());
        data.put("originPlace", product.getOriginPlace());
        data.put("shelfLifeDays", product.getShelfLifeDays());
        data.put("barcode", c);
        return data;
    }

    /** Luhn 校验（右侧起隔位翻倍） */
    private static boolean luhnValid(String digits) {
        int sum = 0;
        boolean dbl = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }

    /** 详情静态装配（纯读无副作用，供缓存装载；价格/折扣/库存/状态由 detail() 实时叠加） */
    private ProductDetailVO loadDetail(Long id) {
        Product product = productMapper.selectById(id);
        if (product == null) {
            return MISSING_DETAIL;
        }
        Category category = categoryMapper.selectById(product.getCategoryId());
        Merchant merchant = merchantMapper.selectById(product.getMerchantId());

        ProductDetailVO vo = new ProductDetailVO();
        vo.setId(product.getId());
        vo.setName(product.getName());
        vo.setSubtitle(product.getSubtitle());
        vo.setMainImage(product.getMainImage());
        if (StringUtils.hasText(product.getImages())) {
            vo.setImages(List.of(product.getImages().split(",")));
        } else {
            vo.setImages(Collections.singletonList(product.getMainImage()));
        }
        vo.setPrice(product.getPrice());
        vo.setOriginalPrice(product.getOriginalPrice());
        // stock / status / 折扣 / 销量由 detail() 每次实时读取，静态缓存不存易变快照
        vo.setUnit(product.getUnit());
        vo.setSpecWeight(product.getSpecWeight());
        vo.setWeightTolerance(product.getWeightTolerance());
        vo.setQualityReportUrl(product.getQualityReportUrl());
        vo.setQualityReportName(product.getQualityReportName());
        vo.setServingTag(product.getServingTag());
        vo.setOriginPlace(product.getOriginPlace());
        vo.setShelfLifeDays(product.getShelfLifeDays());
        vo.setProductionDate(product.getProductionDate());
        vo.setExpiryDate(product.getExpiryDate());
        vo.setFreshnessLevel(product.getFreshnessLevel());
        vo.setColdChainRequired(product.getColdChainRequired());
        vo.setDescription(product.getDescription());
        vo.setCategoryId(product.getCategoryId());
        vo.setCategoryName(category != null ? category.getName() : null);
        vo.setMerchantId(product.getMerchantId());
        vo.setMerchantName(merchant != null ? merchant.getShopName() : null);
        vo.setMerchantLogo(merchant != null ? merchant.getLogo() : null);
        vo.setMerchantColdChainCertified(merchant != null ? merchant.getColdChainCertified() : null);
        // 上下架状态随详情返回：下架商品保留只读展示（历史订单用户仍可查看），但购买入口会被禁用
        vo.setStatus(product.getStatus());

        // 相关推荐：同分类热销（排除自身）；id 作稳定 tiebreaker
        List<Product> related = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .eq(Product::getCategoryId, product.getCategoryId())
                .ne(Product::getId, id)
                .orderByDesc(Product::getSales)
                .orderByDesc(Product::getId)
                .last("limit 4"));
        vo.setRelatedProducts(related.stream().map(this::toSimpleVO).toList());
        return vo;
    }

    @Override
    public List<ProductVO> hotList(int limit) {
        // 上限 50 与镜像 /products/hot 对齐：避免 ?limit=100000 触发超大 LIMIT 与 VO 映射
        int n = Math.min(Math.max(limit, 1), 50);
        // 榜单排序（销量）缓存 60s；返回前用实时商品行/折扣覆盖价格、库存、销量、上下架。
        // 排序变化最多滞后 60s，但不会出现“首页旧价、详情新价”。
        List<ProductVO> cached = cache.get(HOT_CACHE_PREFIX + n, 60_000L, () -> loadHot(n));
        return hydrateCached(cached, false);
    }

    private List<ProductVO> loadHot(int limit) {
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .orderByDesc(Product::getSales)
                .orderByDesc(Product::getId)
                .last("limit " + Math.max(limit, 1)));
        Map<Long, DiscountReminder> discountMap = activeDiscountMap(
                products.stream().map(Product::getId).toList());
        Map<Long, String> categoryNames = categoryNames(
                products.stream().map(Product::getCategoryId).distinct().toList());
        Map<Long, String> merchantNames = merchantNames(
                products.stream().map(Product::getMerchantId).distinct().toList());
        Set<Long> newMerchants = newMerchantIds(
                products.stream().map(Product::getMerchantId).distinct().toList());
        return products.stream()
                .map(p -> toVO(p, discountMap.get(p.getId()),
                        categoryNames.get(p.getCategoryId()),
                        merchantNames.get(p.getMerchantId()),
                        newMerchants.contains(p.getMerchantId())))
                .toList();
    }

    @Override
    public List<ProductVO> recommend(Long userId, Long seedProductId, Long preferCategoryId, int limit) {
        int n = Math.min(Math.max(limit, 1), 20);
        // 进程内缓存（60s）：推荐为读多写少的热点接口，避免每次全表内存打分
        String key = "recommend:" + (userId == null ? "anon" : userId) + ":"
                + (seedProductId == null ? "n" : seedProductId) + ":"
                + (preferCategoryId == null ? "n" : preferCategoryId) + ":" + n;
        List<ProductVO> cached = cache.get(key, 60_000L,
                () -> recommendInternal(userId, seedProductId, preferCategoryId, n));
        // 排序/推荐理由可缓存，价格、库存、销量、上下架每次实时校正；下架/售罄项立即剔除
        return hydrateCached(cached, true);
    }

    /** 推荐打分计算（已与缓存层解耦） */
    private List<ProductVO> recommendInternal(Long userId, Long seedProductId, Long preferCategoryId, int limit) {
        int n = Math.min(Math.max(limit, 1), 20);
        List<Product> candidates = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .gt(Product::getStock, 0));
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        Product seed = seedProductId == null ? null : productMapper.selectById(seedProductId);
        if (seed != null && !Integer.valueOf(1).equals(seed.getStatus())) {
            seed = null; // 种子商品已下架则退化为「猜你喜欢」
        }

        // 用户偏好分类：购物车 / 近 10 单已购 + 近 30 天行为（点击/加购/下单）所属分类
        Set<Long> preferCategories = new LinkedHashSet<>();
        Map<Long, Double> behaviorWeights = Collections.emptyMap();
        Map<Long, Integer> cfScores = Collections.emptyMap();
        if (userId != null) {
            preferCategories.addAll(userPreferCategories(userId));
            preferCategories.addAll(behaviorService.getRecentCategoryIds(userId, 30));
            behaviorWeights = behaviorService.getProductWeights(userId, 30);
            // 协同过滤：相似用户也感兴趣的商品
            cfScores = collaborativeFilteringService.recommendScores(userId, 20);
        }
        if (preferCategoryId != null) {
            preferCategories.add(preferCategoryId);
        }

        long maxSales = candidates.stream()
                .mapToLong(p -> p.getSales() == null ? 0L : p.getSales()).max().orElse(1L);
        BigDecimal seedPrice = seed == null ? null : seed.getPrice();

        // 候选集临期折扣映射：用于临期加权（提升折扣品曝光与转化）
        Map<Long, DiscountReminder> candidateDiscounts = activeDiscountMap(
                candidates.stream().map(Product::getId).toList());

        List<Scored> scored = new ArrayList<>();
        // 新店扶持（冷启动）：入驻 ≤ merchant.new-boost.days 天的商家商品在推荐位加权曝光
        Set<Long> boostedNewMerchants = newMerchantIds(
                candidates.stream().map(Product::getMerchantId).filter(Objects::nonNull).distinct().toList());
        for (Product p : candidates) {
            if (seed != null && seed.getId().equals(p.getId())) {
                continue; // 详情页推荐时排除自身
            }
            double score = 0;
            List<String> reasons = new ArrayList<>();
            if (seed != null && Objects.equals(p.getCategoryId(), seed.getCategoryId())) {
                score += 40;
                reasons.add("同分类");
            }
            if (preferCategories.contains(p.getCategoryId())) {
                score += 20;
                reasons.add(reasons.isEmpty() ? "符合你的偏好" : "你的偏好");
            }
            if (seed != null && Objects.equals(p.getFreshnessLevel(), seed.getFreshnessLevel())) {
                score += 15;
                reasons.add("同新鲜度");
            }
            if (seed != null && Integer.valueOf(1).equals(p.getColdChainRequired())
                    && Objects.equals(p.getColdChainRequired(), seed.getColdChainRequired())) {
                score += 5;
            }
            double hot = 30.0 * (p.getSales() == null ? 0L : p.getSales()) / Math.max(1L, maxSales);
            score += hot;
            if (hot >= 24) {
                reasons.add("热销");
            }
            if (seedPrice != null && p.getPrice() != null && seedPrice.doubleValue() > 0) {
                double ratio = Math.abs(p.getPrice().doubleValue() - seedPrice.doubleValue())
                        / seedPrice.doubleValue();
                if (ratio <= 0.3) {
                    score += 10;
                    reasons.add("价格相近");
                }
            }
            // 临期折扣加权：临期商品优先曝光，提升去化率与转化率
            if (candidateDiscounts.containsKey(p.getId())) {
                score += 25;
                reasons.add("临期折扣");
            }
            // 行为加权（维度1）：用户近期点击/加购/下单越频繁，越优先曝光
            double bw = behaviorWeights.getOrDefault(p.getId(), 0.0);
            if (bw > 0) {
                score += Math.min(30.0, bw * 6.0);
                reasons.add(bw >= 3 ? "你常加购/购买" : "你常浏览");
            }
            // 协同过滤加权：相似用户也感兴趣的商品
            Integer cf = cfScores.get(p.getId());
            if (cf != null && cf > 0) {
                score += Math.min(40.0, cf * 5.0);
                reasons.add("相似用户也买");
            }
            // 新店扶持加权：与临期折扣同档（25 分），冷启动期新店商品获得稳定曝光
            if (p.getMerchantId() != null && boostedNewMerchants.contains(p.getMerchantId())) {
                score += 25;
                reasons.add("新店入驻扶持");
            }
            if (reasons.isEmpty()) {
                reasons.add("热销推荐");
            }
            scored.add(new Scored(p, score, reasons.stream().distinct().limit(2).toList()));
        }

        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(s -> s.product().getId()));

        List<Product> picked = scored.stream().limit(n).map(Scored::product).toList();
        Map<Long, DiscountReminder> discountMap = activeDiscountMap(picked.stream().map(Product::getId).toList());
        Map<Long, String> categoryNames = categoryNames(
                picked.stream().map(Product::getCategoryId).distinct().toList());
        Map<Long, String> merchantNames = merchantNames(
                picked.stream().map(Product::getMerchantId).distinct().toList());
        Set<Long> pickedNewMerchants = newMerchantIds(
                picked.stream().map(Product::getMerchantId).distinct().toList());

        return scored.stream().limit(n).map(s -> {
            ProductVO vo = toVO(s.product(), discountMap.get(s.product().getId()),
                    categoryNames.get(s.product().getCategoryId()),
                    merchantNames.get(s.product().getMerchantId()),
                    pickedNewMerchants.contains(s.product().getMerchantId()));
            vo.setRecommendReason(String.join("·", s.reasons()));
            vo.setRecommendScore(Math.round(s.score() * 10) / 10.0);
            return vo;
        }).toList();
    }

    @Override
    public CartCrossSellVO cartCrossSell(Long userId, int limit) {
        int n = Math.min(Math.max(limit, 1), 8);
        List<Long> cartIds = cartItemMapper.selectList(new LambdaQueryWrapper<CartItem>()
                        .eq(CartItem::getUserId, userId))
                .stream().map(CartItem::getProductId).filter(Objects::nonNull).distinct().toList();
        Set<Long> cartSet = new HashSet<>(cartIds);

        // 全站已支付订单的商品篮子（PAID 及以上），与镜像 P1-5 同口径
        List<Order> paidOrders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .in(Order::getStatus, List.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED")));
        Map<Long, List<Long>> baskets = new HashMap<>();
        if (!paidOrders.isEmpty()) {
            orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                            .in(OrderItem::getOrderId, paidOrders.stream().map(Order::getId).toList()))
                    .forEach(i -> {
                        if (i.getProductId() != null) {
                            baskets.computeIfAbsent(i.getOrderId(), k -> new ArrayList<>())
                                    .add(i.getProductId());
                        }
                    });
        }

        // 共现打分：每个含购物车商品的篮子，为其余商品累加命中的购物车商品数
        Map<Long, Integer> coCount = new LinkedHashMap<>();
        Map<Long, Set<Long>> coWith = new HashMap<>();
        if (!cartSet.isEmpty()) {
            for (List<Long> ids : baskets.values()) {
                List<Long> distinct = ids.stream().distinct().toList();
                if (distinct.size() < 2) {
                    continue;
                }
                List<Long> hit = distinct.stream().filter(cartSet::contains).toList();
                if (hit.isEmpty()) {
                    continue;
                }
                for (Long pid : distinct) {
                    if (cartSet.contains(pid)) {
                        continue;
                    }
                    coCount.merge(pid, hit.size(), Integer::sum);
                    coWith.computeIfAbsent(pid, k -> new LinkedHashSet<>()).addAll(hit);
                }
            }
        }

        List<Product> cartProducts = cartIds.isEmpty() ? List.of() : productMapper.selectBatchIds(cartIds);
        Map<Long, String> allNames = new HashMap<>();
        cartProducts.forEach(p -> allNames.put(p.getId(), p.getName()));
        List<Product> coProducts = coCount.isEmpty() ? List.of()
                : productMapper.selectBatchIds(coCount.keySet());
        Map<Long, Product> coProductMap = coProducts.stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        coProducts.forEach(p -> allNames.put(p.getId(), p.getName()));

        List<Product> chosen = new ArrayList<>();
        Map<Long, String> reasonMap = new HashMap<>();
        Map<Long, Integer> coCountMap = new HashMap<>();
        Map<Long, String> strategyMap = new HashMap<>();
        for (Map.Entry<Long, Integer> e : coCount.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue()).toList()) {
            Product p = coProductMap.get(e.getKey());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())
                    || p.getStock() == null || p.getStock() <= 0) {
                continue;
            }
            List<String> withNames = coWith.getOrDefault(p.getId(), Set.of()).stream()
                    .map(allNames::get).filter(Objects::nonNull).limit(2).toList();
            chosen.add(p);
            reasonMap.put(p.getId(), withNames.isEmpty() ? "常一起买"
                    : "常与「" + String.join("、", withNames) + "」一起买");
            coCountMap.put(p.getId(), e.getValue());
            strategyMap.put(p.getId(), "CO_PURCHASE");
            if (chosen.size() >= n) {
                break;
            }
        }

        // 冷启动兜底：共现不足时按购物车商品所属分类的热销补位，空车退化为全站热销
        if (chosen.size() < n) {
            Set<Long> exclude = new HashSet<>(cartSet);
            chosen.forEach(p -> exclude.add(p.getId()));
            Set<Long> cartCategories = cartProducts.stream()
                    .map(Product::getCategoryId).filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            List<Product> fill = productMapper.selectList(new LambdaQueryWrapper<Product>()
                            .eq(Product::getStatus, 1).gt(Product::getStock, 0))
                    .stream()
                    .filter(p -> !exclude.contains(p.getId()))
                    .sorted(Comparator
                            .comparingInt((Product p) -> cartCategories.contains(p.getCategoryId()) ? 1 : 0)
                            .reversed()
                            .thenComparing(p -> p.getSales() == null ? 0 : -p.getSales()))
                    .limit(n - chosen.size())
                    .toList();
            for (Product p : fill) {
                chosen.add(p);
                reasonMap.put(p.getId(), cartCategories.contains(p.getCategoryId()) ? "同类热销" : "大家都在买");
                coCountMap.put(p.getId(), 0);
                strategyMap.put(p.getId(), "HOT_FALLBACK");
            }
        }

        List<Long> chosenIds = chosen.stream().map(Product::getId).toList();
        Map<Long, DiscountReminder> discounts = activeDiscountMap(chosenIds);
        Map<Long, String> categoryNames = categoryNames(
                chosen.stream().map(Product::getCategoryId).filter(Objects::nonNull).distinct().toList());
        Map<Long, String> merchantNames = merchantNames(
                chosen.stream().map(Product::getMerchantId).filter(Objects::nonNull).distinct().toList());
        Set<Long> chosenNewMerchants = newMerchantIds(
                chosen.stream().map(Product::getMerchantId).filter(Objects::nonNull).distinct().toList());

        List<CartCrossSellItemVO> items = new ArrayList<>();
        for (Product p : chosen) {
            CartCrossSellItemVO item = new CartCrossSellItemVO();
            BeanUtils.copyProperties(toVO(p, discounts.get(p.getId()),
                    categoryNames.get(p.getCategoryId()),
                    merchantNames.get(p.getMerchantId()),
                    chosenNewMerchants.contains(p.getMerchantId())), item);
            item.setReason(reasonMap.get(p.getId()));
            item.setCoCount(coCountMap.getOrDefault(p.getId(), 0));
            item.setStrategy(strategyMap.get(p.getId()));
            items.add(item);
        }

        CartCrossSellVO vo = new CartCrossSellVO();
        vo.setItems(items);
        vo.setCartEmpty(cartIds.isEmpty());
        List<CartCrossSellVO.BasedOn> basedOn = new ArrayList<>();
        for (Long id : cartIds) {
            CartCrossSellVO.BasedOn b = new CartCrossSellVO.BasedOn();
            b.setProductId(id);
            b.setName(allNames.get(id));
            basedOn.add(b);
        }
        vo.setBasedOn(basedOn);
        if (cartIds.isEmpty()) {
            vo.setSummary("大家都在买");
        } else {
            String names = cartIds.stream().map(allNames::get).filter(Objects::nonNull).limit(2)
                    .collect(Collectors.joining("、"));
            vo.setSummary("买「" + names + "」的人还买了");
        }
        return vo;
    }

    /** 打分中间态：商品 + 得分 + 推荐理由 */
    private record Scored(Product product, double score, List<String> reasons) {
    }

    /** 用户偏好分类：购物车现有商品 + 近 10 单已购商品的分类 */
    private Set<Long> userPreferCategories(Long userId) {
        Set<Long> productIds = new LinkedHashSet<>();
        cartItemMapper.selectList(new LambdaQueryWrapper<CartItem>().eq(CartItem::getUserId, userId))
                .forEach(c -> productIds.add(c.getProductId()));
        List<Order> recentOrders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId).orderByDesc(Order::getId).last("limit 10"));
        if (!recentOrders.isEmpty()) {
            List<Long> orderIds = recentOrders.stream().map(Order::getId).toList();
            orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds))
                    .forEach(i -> productIds.add(i.getProductId()));
        }
        productIds.removeIf(Objects::isNull);
        if (productIds.isEmpty()) {
            return Collections.emptySet();
        }
        return productMapper.selectBatchIds(productIds).stream()
                .map(Product::getCategoryId).filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    // ---------- 私有工具 ----------

    /** 转义 LIKE 通配符：MySQL 默认以反斜杠为 LIKE 转义符，使 % _ 按字面量匹配 */
    private String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private List<DiscountReminder> activeDiscounts() {
        return discountReminderMapper.selectList(new LambdaQueryWrapper<DiscountReminder>()
                .eq(DiscountReminder::getStatus, 1)
                .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                .gt(DiscountReminder::getEndTime, LocalDateTime.now()));
    }

    private Map<Long, DiscountReminder> activeDiscountMap(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return discountReminderMapper.selectList(new LambdaQueryWrapper<DiscountReminder>()
                        .in(DiscountReminder::getProductId, productIds)
                        .eq(DiscountReminder::getStatus, 1)
                        .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                        .gt(DiscountReminder::getEndTime, LocalDateTime.now())
                        // 同一商品多条生效折扣时固定取最早一条，与 EFFECTIVE_PRICE_SQL / 详情的
                        // ORDER BY id LIMIT 1 一致，避免列表价与详情价不一致
                        .orderByAsc(DiscountReminder::getId))
                .stream().collect(Collectors.toMap(DiscountReminder::getProductId,
                        Function.identity(), (a, b) -> a));
    }

    private Map<Long, String> categoryNames(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return categoryMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName, (a, b) -> a));
    }

    private Map<Long, String> merchantNames(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return merchantMapper.selectBatchIds(ids).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(Merchant::getId, Merchant::getShopName, (a, b) -> a));
    }

    /**
     * 新店扶持（冷启动流量倾斜）：入驻 ≤ merchant.new-boost.days 天的商家 id 集合。
     * 推荐打分加权 + 商品 VO newMerchant 标记（前端「新店」角标）共用本判定。
     */
    private Set<Long> newMerchantIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptySet();
        }
        LocalDateTime threshold = LocalDateTime.now().minusDays(newBoostDays);
        return merchantMapper.selectBatchIds(ids).stream()
                .filter(Objects::nonNull)
                .filter(m -> m.getCreatedAt() != null && m.getCreatedAt().isAfter(threshold))
                .map(Merchant::getId)
                .collect(Collectors.toSet());
    }

    /**
     * 缓存列表实时校正：缓存只负责排序/推荐理由，价格、折扣、库存、销量、上下架每次读库覆盖。
     * 多实例、活动开始/结束、改价、下架无需等待本地缓存失效；已删除/下架/售罄项直接剔除。
     */
    private List<ProductVO> hydrateCached(List<ProductVO> cached, boolean requireInStock) {
        if (cached == null || cached.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> ids = cached.stream().map(ProductVO::getId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        Map<Long, Product> liveMap = productMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        Map<Long, DiscountReminder> discountMap = activeDiscountMap(ids);
        Map<Long, String> merchantNames = merchantNames(
                cached.stream().map(ProductVO::getMerchantId).filter(Objects::nonNull).distinct().toList());
        List<ProductVO> result = new ArrayList<>(cached.size());
        for (ProductVO base : cached) {
            Product p = liveMap.get(base.getId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                continue;
            }
            if (requireInStock && (p.getStock() == null || p.getStock() <= 0)) {
                continue;
            }
            ProductVO vo = new ProductVO();
            BeanUtils.copyProperties(base, vo);
            DiscountReminder discount = discountMap.get(p.getId());
            vo.setPrice(discount != null ? discount.getDiscountPrice() : p.getPrice());
            vo.setOriginalPrice(p.getOriginalPrice());
            vo.setDiscountPrice(discount != null ? discount.getDiscountPrice() : null);
            vo.setDiscountRate(discount != null ? discount.getDiscountRate() : null);
            vo.setStock(p.getStock());
            vo.setSales(p.getSales());
            vo.setStatus(p.getStatus());
            if (p.getMerchantId() != null && merchantNames.containsKey(p.getMerchantId())) {
                vo.setMerchantId(p.getMerchantId());
                vo.setMerchantName(merchantNames.get(p.getMerchantId()));
            }
            result.add(vo);
        }
        return result;
    }

    private ProductVO toSimpleVO(Product p) {
        return toVO(p, null, null, null);
    }

    private ProductVO toVO(Product p, DiscountReminder discount, String categoryName, String merchantName) {
        return toVO(p, discount, categoryName, merchantName, false);
    }

    private ProductVO toVO(Product p, DiscountReminder discount, String categoryName, String merchantName,
                           boolean newMerchant) {
        ProductVO vo = new ProductVO();
        vo.setId(p.getId());
        vo.setName(p.getName());
        vo.setSubtitle(p.getSubtitle());
        vo.setMainImage(p.getMainImage());
        vo.setPrice(discount != null ? discount.getDiscountPrice() : p.getPrice());
        vo.setOriginalPrice(p.getOriginalPrice());
        vo.setDiscountPrice(discount != null ? discount.getDiscountPrice() : null);
        vo.setDiscountRate(discount != null ? discount.getDiscountRate() : null);
        vo.setStock(p.getStock());
        vo.setUnit(p.getUnit());
        vo.setServingTag(p.getServingTag());
        vo.setOriginPlace(p.getOriginPlace());
        vo.setExpiryDate(p.getExpiryDate());
        vo.setFreshnessLevel(p.getFreshnessLevel());
        vo.setColdChainRequired(p.getColdChainRequired());
        vo.setSales(p.getSales());
        vo.setCategoryId(p.getCategoryId());
        vo.setCategoryName(categoryName);
        vo.setMerchantId(p.getMerchantId());
        vo.setMerchantName(merchantName);
        vo.setNewMerchant(newMerchant);
        return vo;
    }
}
