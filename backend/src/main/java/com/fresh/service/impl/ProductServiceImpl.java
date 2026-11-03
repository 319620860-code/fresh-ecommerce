package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.SimpleCache;
import com.fresh.dto.CartCrossSellItemVO;
import com.fresh.dto.CartCrossSellVO;
import com.fresh.dto.ProductDetailVO;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;
import com.fresh.dto.TemperaturePointVO;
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

    @Override
    public Page<ProductVO> page(ProductPageQuery query) {
        // 与 MyBatis-Plus 分页拦截器 maxLimit 对齐：关键字相关性排序等内存分支不走拦截器，
        // 若此处不钳制，?size=100000 仍会在内存分支切片出超大响应
        query.setPage(query.getPage() == null || query.getPage() < 1 ? 1 : query.getPage());
        query.setSize(query.getSize() == null || query.getSize() < 1 ? 12 : Math.min(query.getSize(), 100));

        LambdaQueryWrapper<Product> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Product::getStatus, 1); // 仅上架商品

        if (query.getCategoryId() != null) {
            // 选中一级分类时必须包含其子类商品，否则「肉禽蛋品」会漏掉子类「牛排羊肉 / 禽蛋类」
            // 下的全部商品（与前端 mock 的过滤口径保持一致）
            List<Long> categoryIds = new ArrayList<>();
            categoryIds.add(query.getCategoryId());
            categoryMapper.selectList(new LambdaQueryWrapper<Category>()
                            .eq(Category::getParentId, query.getCategoryId()))
                    .forEach(c -> categoryIds.add(c.getId()));
            wrapper.in(Product::getCategoryId, categoryIds);
        }
        if (StringUtils.hasText(query.getKeyword())) {
            // 同义词扩展：用户输入「番茄」可命中「西红柿」等别名，降低搜索无结果率；
            // 同时转义 LIKE 通配符（% _ \），避免 "%" 匹配全表或 "_" 行为不可预期。
            // 注意：每个同义词用 (name LIKE t OR subtitle LIKE t) 包裹，词与词之间用 .or() 连接，
            // 否则会被 MyBatis-Plus 解析为 "sub LIKE a AND name LIKE b" 的错误优先级。
            List<String> terms = SearchSynonyms.expand(query.getKeyword().trim());
            wrapper.and(w -> {
                for (int i = 0; i < terms.size(); i++) {
                    if (i > 0) w.or();
                    String term = terms.get(i);
                    String esc = escapeLike(term);
                    if (term.length() >= 2) {
                        // 全文索引优先（ngram 分词，2 字及以上），LIKE 兜底保证召回不降
                        w.apply("MATCH(name, subtitle) AGAINST({0})", term)
                                .or().like(Product::getName, esc)
                                .or().like(Product::getSubtitle, esc);
                    } else {
                        // 单字：ngram 分词需 ≥2 字，退回 LIKE
                        w.like(Product::getName, esc).or().like(Product::getSubtitle, esc);
                    }
                }
            });
        }
        if (StringUtils.hasText(query.getFreshnessLevel())) {
            wrapper.eq(Product::getFreshnessLevel, query.getFreshnessLevel());
        }
        if (Boolean.TRUE.equals(query.getColdChain())) {
            wrapper.eq(Product::getColdChainRequired, 1);
        }
        // 宣传页导流进店：/products?merchant=N 只看该商家的货（与 web-preview mock 的 merchantId 过滤口径一致）
        if (query.getMerchantId() != null) {
            wrapper.eq(Product::getMerchantId, query.getMerchantId());
        }
        if (Boolean.TRUE.equals(query.getDiscount())) {
            List<Long> discountedIds = activeDiscounts().stream()
                    .map(DiscountReminder::getProductId).distinct().toList();
            if (discountedIds.isEmpty()) {
                return new Page<>(query.getPage(), query.getSize());
            }
            wrapper.in(Product::getId, discountedIds);
        }
        // D6 一人食场景：按份量标签筛选（SMALL-一人份小包装）
        if (query.getServingTag() != null && !query.getServingTag().isBlank()) {
            wrapper.eq(Product::getServingTag, query.getServingTag().trim());
        }

        // 相关性优先（维度5）：关键词搜索且未显式指定排序时，
        // 按「名称完全匹配 > 名称前缀 > 名称包含 > 副标题包含 > 仅同义词命中」打分排序，
        // 保证最相关商品靠前（此前固定按销量排序，可能把精确命中商品排到后面）。
        boolean hasKeyword = StringUtils.hasText(query.getKeyword());
        boolean defaultSort = !("price_asc".equals(query.getSort())
                || "price_desc".equals(query.getSort()) || "new".equals(query.getSort()));
        if (hasKeyword && defaultSort) {
            List<Product> matched = productMapper.selectList(wrapper);
            matched.sort(relevanceComparator(query.getKeyword().trim()));
            long pageNo = query.getPage() == null || query.getPage() < 1 ? 1 : query.getPage();
            long size = query.getSize() == null || query.getSize() < 1 ? 12 : query.getSize();
            long total = matched.size();
            int from = safeOffset(pageNo, size, matched.size());
            int to = (int) Math.min((long) from + size, total);
            return toVoPage(matched.subList(from, to), total, pageNo, size);
        }

        // 排序：价格排序必须按「到手价」——列表展示的是折扣价（vo.price = discountPrice），
        // 而 DB 的 price 是原价，直接 SQL 按 price 排序会出现「59.9 排在 44.2 前面」的错乱。
        // 商品规模有限，这里取候选集后按到手价内存排序再分页（与关键词相关性排序同一策略）。
        if ("price_asc".equals(query.getSort()) || "price_desc".equals(query.getSort())) {
            List<Product> matched = productMapper.selectList(wrapper);
            if (matched.isEmpty()) {
                return new Page<>(query.getPage(), query.getSize());
            }
            Map<Long, DiscountReminder> discountMap = activeDiscountMap(
                    matched.stream().map(Product::getId).toList());
            Comparator<Product> byEffective = Comparator.comparing(p -> {
                DiscountReminder d = discountMap.get(p.getId());
                BigDecimal effective = d != null && d.getDiscountPrice() != null
                        ? d.getDiscountPrice() : p.getPrice();
                return effective == null ? BigDecimal.ZERO : effective;
            });
            matched.sort("price_asc".equals(query.getSort()) ? byEffective : byEffective.reversed());
            long pageNo = query.getPage() == null || query.getPage() < 1 ? 1 : query.getPage();
            long size = query.getSize() == null || query.getSize() < 1 ? 12 : query.getSize();
            int from = safeOffset(pageNo, size, matched.size());
            int to = (int) Math.min((long) from + size, matched.size());
            return toVoPage(matched.subList(from, to), matched.size(), pageNo, size);
        }

        // 排序：默认综合（销量降序）；均带 id 次序作稳定 tiebreaker——
        // 演示数据销量/时间戳大量相同，无次级次序时 MySQL 返回顺序不稳定，
        // 会导致分页跨页重复或跳过（也令依赖「列表首条」的用例偶发失败）。
        if ("new".equals(query.getSort())) {
            wrapper.orderByDesc(Product::getCreatedAt).orderByDesc(Product::getId);
        } else {
            wrapper.orderByDesc(Product::getSales).orderByDesc(Product::getId);
        }

        Page<Product> page = productMapper.selectPage(
                new Page<>(query.getPage(), query.getSize()), wrapper);
        return toVoPage(page.getRecords(), page.getTotal(), page.getCurrent(), page.getSize());
    }

    /** 分页偏移安全计算：超大 page 时 (pageNo-1)*size 会溢出为负数，钳制到集合尾部返回空页 */
    private int safeOffset(long pageNo, long size, int total) {
        long offset = (pageNo - 1) * size;
        if (offset < 0 || offset > total) {
            offset = total;
        }
        return (int) offset;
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

    /** 关键词相关性比较器：分档越小越靠前；同档按销量降序兜底。 */
    private Comparator<Product> relevanceComparator(String keyword) {
        String kw = keyword == null ? "" : keyword.toLowerCase();
        return Comparator
                .comparingInt((Product p) -> relevanceScore(p, kw))
                .thenComparing(Comparator.comparingInt(
                        (Product p) -> p.getSales() == null ? 0 : p.getSales()).reversed());
    }

    /** 相关度分档：0=名称完全匹配 1=名称前缀 2=名称包含 3=副标题包含 4=仅同义词命中。 */
    private int relevanceScore(Product p, String kw) {
        if (kw.isEmpty()) {
            return 4;
        }
        String name = p.getName() == null ? "" : p.getName().toLowerCase();
        String sub = p.getSubtitle() == null ? "" : p.getSubtitle().toLowerCase();
        if (name.equals(kw)) return 0;
        if (name.startsWith(kw)) return 1;
        if (name.contains(kw)) return 2;
        if (sub.contains(kw)) return 3;
        return 4;
    }

    @Override
    public ProductDetailVO detail(Long id) {
        // D7 缓存扩面：详情页为高频读（每次进页必调），进程内缓存 60s；
        // 商品写操作（商家端增/改/上下架/删）统一 evictPrefix("product:detail:")。
        // loader 抛出的 BizException 由 SimpleCache 直接向外传播且不写回，下架商品不会缓存脏数据。
        ProductDetailVO vo = cache.get("product:detail:" + id, 60_000L, () -> loadDetail(id));
        if (vo == null) {
            throw new BizException("商品不存在或已下架");
        }
        return vo;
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

    /** 详情装配（纯读无副作用，供缓存装载） */
    private ProductDetailVO loadDetail(Long id) {
        Product product = productMapper.selectById(id);
        if (product == null || !Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException("商品不存在或已下架");
        }
        Category category = categoryMapper.selectById(product.getCategoryId());
        Merchant merchant = merchantMapper.selectById(product.getMerchantId());
        DiscountReminder discount = discountReminderMapper.selectOne(
                new LambdaQueryWrapper<DiscountReminder>()
                        .eq(DiscountReminder::getProductId, id)
                        .eq(DiscountReminder::getStatus, 1)
                        .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                        .gt(DiscountReminder::getEndTime, LocalDateTime.now())
                        .last("limit 1"));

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
        vo.setPrice(discount != null ? discount.getDiscountPrice() : product.getPrice());
        vo.setOriginalPrice(product.getOriginalPrice());
        vo.setDiscountPrice(discount != null ? discount.getDiscountPrice() : null);
        vo.setDiscountRate(discount != null ? discount.getDiscountRate() : null);
        vo.setStock(product.getStock());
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
        vo.setSales(product.getSales());
        vo.setDescription(product.getDescription());
        vo.setCategoryId(product.getCategoryId());
        vo.setCategoryName(category != null ? category.getName() : null);
        vo.setMerchantId(product.getMerchantId());
        vo.setMerchantName(merchant != null ? merchant.getShopName() : null);
        vo.setMerchantLogo(merchant != null ? merchant.getLogo() : null);
        vo.setMerchantColdChainCertified(merchant != null ? merchant.getColdChainCertified() : null);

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
        // 热销榜属于读多写少数据：进程内缓存 60s，商品写操作时由商家端主动失效
        return cache.get(HOT_CACHE_PREFIX + n, 60_000L, () -> loadHot(n));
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
        return cache.get(key, 60_000L, () -> recommendInternal(userId, seedProductId, preferCategoryId, n));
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
                        .gt(DiscountReminder::getEndTime, LocalDateTime.now()))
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
