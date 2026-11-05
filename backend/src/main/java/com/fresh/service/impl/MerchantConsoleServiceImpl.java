package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.SimpleCache;
import com.fresh.dto.BusinessOverviewVO;
import com.fresh.dto.DeliverySettingsForm;
import com.fresh.dto.DeliverySettingsVO;
import com.fresh.dto.FulfillmentCostVO;
import com.fresh.dto.MerchantProductForm;
import com.fresh.dto.OrderVO;
import com.fresh.dto.ProductVO;
import com.fresh.dto.ReviewAdminVO;
import com.fresh.dto.SalesTrendVO;
import com.fresh.entity.Category;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.AfterSaleService;
import com.fresh.service.AmapWebService;
import com.fresh.service.MerchantConsoleService;
import com.fresh.service.OrderService;
import com.fresh.service.ReviewService;
import com.fresh.service.StockLogService;
import com.fresh.service.BatchStockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 商家端实现：所有数据按 merchantId 隔离。
 */
@Service
public class MerchantConsoleServiceImpl implements MerchantConsoleService {

    /** 商品图片地址白名单：/products/<安全文件名>，禁止 ../ 等路径分隔，防穿越 */
    private static final java.util.regex.Pattern IMAGE_URL_PATTERN =
            java.util.regex.Pattern.compile("^/products/[A-Za-z0-9._-]+\\.(svg|jpg|jpeg|png|webp|gif)$", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * 质检报告地址白名单：与 /api/upload/report 的可上传格式对齐（图片 + PDF）。
     * 原先复用图片白名单，导致上传 PDF 成功但保存商品被拒「质检报告地址非法」。
     */
    private static final java.util.regex.Pattern REPORT_URL_PATTERN =
            java.util.regex.Pattern.compile("^/products/[A-Za-z0-9._-]+\\.(svg|jpg|jpeg|png|webp|gif|pdf)$", java.util.regex.Pattern.CASE_INSENSITIVE);

    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private com.fresh.mapper.PlatformShipmentMapper platformShipmentMapper;

    @Autowired
    private AmapWebService amapWebService;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private OrderService orderService;
    @Autowired
    private AfterSaleService afterSaleService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private StockLogService stockLogService;
    @Autowired
    private BatchStockService batchStockService;
    @Autowired
    private DiscountReminderMapper discountReminderMapper;
    @Autowired
    private SimpleCache cache;

    /** 已支付及以上的订单状态（计入经营统计） */
    private static final List<String> PAID_STATUSES = List.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED");

    // ---------- 商家身份解析 ----------

    /** 由 userId 解析商家 id，并校验审核状态 */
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

    // ---------- 商品 ----------

    @Override
    public Page<ProductVO> pageProducts(Long userId, String keyword, String status, long page, long size) {
        Long merchantId = resolveMerchantId(userId);
        LambdaQueryWrapper<Product> wrapper = new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId);
        if (StringUtils.hasText(keyword)) {
            // 转义 LIKE 通配符，避免 "%" 之类的输入匹配全表
            String kw = keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            wrapper.and(w -> w.like(Product::getName, kw).or().like(Product::getSubtitle, kw));
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(Product::getStatus, "1".equals(status) ? 1 : 0);
        }
        wrapper.orderByDesc(Product::getCreatedAt);
        Page<Product> p = productMapper.selectPage(new Page<>(page, size), wrapper);

        Map<Long, String> catNames = categoryNames(
                p.getRecords().stream().map(Product::getCategoryId).distinct().toList());
        Page<ProductVO> voPage = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        voPage.setRecords(p.getRecords().stream().map(pr -> toProductVO(pr, catNames.get(pr.getCategoryId()))).toList());
        return voPage;
    }

    /** 价格/库存合法性：负数或 0 价会污染统计、排序与结算数据（新建与编辑共用） */
    private void validatePricing(MerchantProductForm form) {
        if (form.getPrice() != null && form.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("商品售价必须大于 0");
        }
        if (form.getOriginalPrice() != null && form.getOriginalPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("商品原价必须大于 0");
        }
        if (form.getStock() != null && form.getStock() < 0) {
            throw new BizException("库存不能为负数");
        }
        if (form.getAlertThreshold() != null && form.getAlertThreshold() < 0) {
            throw new BizException("库存预警阈值不能为负数");
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public ProductVO createProduct(Long userId, MerchantProductForm form) {
        Long merchantId = resolveMerchantId(userId);
        if (!StringUtils.hasText(form.getName())) {
            throw new BizException("商品名称不能为空");
        }
        if (form.getPrice() == null || form.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("请输入有效的售价");
        }
        if (form.getCategoryId() == null) {
            throw new BizException("请选择商品分类");
        }
        validatePricing(form);
        Product p = new Product();
        applyForm(p, form);
        p.setMerchantId(merchantId);
        // 新商品默认下架（草稿态），由商家在后台确认后再上架，避免不完整商品被直接发布
        p.setStatus(0);
        p.setSales(0);
        LocalDateTime now = LocalDateTime.now();
        p.setCreatedAt(now);
        p.setUpdatedAt(now);
        productMapper.insert(p);
        // 记账：新建商品初始库存
        int initialStock = p.getStock() == null ? 0 : p.getStock();
        if (initialStock != 0) {
            stockLogService.record(p.getId(), initialStock, "MANUAL", null, "新建商品初始库存", userId);
        }
        // 建批次：商品库存的可售量必须有批次明细支撑，后续才能 FEFO 扣减
        batchStockService.syncManualStock(p.getId(), initialStock, p.getExpiryDate());
        cache.evictPrefix("product:hot:"); cache.evictPrefix("product:detail:"); // 商品变更后失效热销榜缓存
        return toProductVO(p, categoryName(p.getCategoryId()));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public ProductVO updateProduct(Long userId, Long productId, MerchantProductForm form) {
        Long merchantId = resolveMerchantId(userId);
        Product p = ownedProduct(merchantId, productId);
        // 价格/库存合法性：负数或 0 价会污染统计、排序与结算数据
        validatePricing(form);
        int stockBefore = p.getStock() == null ? 0 : p.getStock();
        BigDecimal priceBefore = p.getPrice();
        applyForm(p, form);
        p.setUpdatedAt(LocalDateTime.now());
        productMapper.updateById(p);
        // 改价即失效生效中的临期/动态折扣（T29-A）：折扣价是建折扣那一刻按当时售价冻结的快照，
        // 读取处（商品详情/列表/购物车/下单）无条件用它覆盖现价。若不失效，商家把售价降到快照
        // 之下时顾客仍按快照成交——成交价高于店里标价。
        if (priceBefore != null && p.getPrice() != null && priceBefore.compareTo(p.getPrice()) != 0) {
            discountReminderMapper.update(null, new LambdaUpdateWrapper<DiscountReminder>()
                    .eq(DiscountReminder::getProductId, productId)
                    .eq(DiscountReminder::getStatus, 1)
                    .set(DiscountReminder::getStatus, 0));
        }
        // 记账：商家后台调整库存（仅库存发生变化时）
        int stockAfter = p.getStock() == null ? 0 : p.getStock();
        if (stockAfter != stockBefore) {
            stockLogService.record(productId, stockAfter - stockBefore, "MANUAL", null,
                    "后台调整库存（" + stockBefore + " → " + stockAfter + "）", userId);
        }
        // 手工改库存同步批次：增加补手工批次，减少按到期日倒序回收
        batchStockService.syncManualStock(productId, stockAfter, p.getExpiryDate());
        cache.evictPrefix("product:hot:"); cache.evictPrefix("product:detail:");
        return toProductVO(p, categoryName(p.getCategoryId()));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void setStatus(Long userId, Long productId, Integer status) {
        Long merchantId = resolveMerchantId(userId);
        Product p = ownedProduct(merchantId, productId);
        if (status != null && (status == 0 || status == 1)) {
            p.setStatus(status);
            p.setUpdatedAt(LocalDateTime.now());
            productMapper.updateById(p);
            cache.evictPrefix("product:hot:"); cache.evictPrefix("product:detail:");
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void removeProduct(Long userId, Long productId) {
        Long merchantId = resolveMerchantId(userId);
        ownedProduct(merchantId, productId);
        productMapper.deleteById(productId);
        cache.evictPrefix("product:hot:"); cache.evictPrefix("product:detail:");
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void setFulfillmentMode(Long userId, Long productId, String mode) {
        Long merchantId = resolveMerchantId(userId);
        Product p = ownedProduct(merchantId, productId);
        // 模式合法性显式校验：非法值拒绝而非静默兜底（对齐准入一致性口径）
        if (!"HOLD".equals(mode) && !"DROPSHIP".equals(mode)) {
            throw new BizException("无效的履约模式，仅支持 HOLD（平台持库）或 DROPSHIP（产地直发）");
        }
        p.setFulfillmentMode(mode);
        p.setUpdatedAt(java.time.LocalDateTime.now());
        productMapper.updateById(p);
        cache.evictPrefix("product:hot:"); cache.evictPrefix("product:detail:");
    }

    @Override
    public java.util.List<OrderVO> dropshipOrders(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        List<Order> orders = orderMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Order>()
                        .eq(Order::getMerchantId, merchantId)
                        .eq(Order::getFulfillmentMode, "DROPSHIP")
                        .orderByDesc(Order::getId)
                        .last("limit 50"));
        java.util.List<OrderVO> out = new java.util.ArrayList<>(orders.size());
        for (Order o : orders) {
            OrderVO vo = new OrderVO();
            vo.setId(o.getId());
            vo.setOrderNo(o.getOrderNo());
            vo.setStatus(o.getStatus());
            vo.setStatusText(statusText(o.getStatus()));
            vo.setOrderType(o.getOrderType());
            vo.setDeliveryType(o.getDeliveryType());
            vo.setDeliveryMode(o.getDeliveryMode());
            vo.setFulfillmentMode(o.getFulfillmentMode());
            vo.setTotalAmount(o.getTotalAmount());
            vo.setFreightAmount(o.getFreightAmount());
            vo.setPayAmount(o.getPayAmount());
            vo.setReceiverName(o.getReceiverName());
            vo.setReceiverPhone(o.getReceiverPhone());
            vo.setPayTime(o.getPayTime());
            vo.setShipTime(o.getShipTime());
            vo.setCreatedAt(o.getCreatedAt());
            // 配送渠道快照（市场化运力对接）：商家端据此前端展示「谁在送」并控制操作按钮
            vo.setDeliveryChannel(o.getDeliveryChannel());
            vo.setPlatformShipNo(o.getPlatformShipNo());
            vo.setPlatformRider(o.getPlatformRider());
            vo.setTrafficSource(o.getTrafficSource());
            vo.setItems(orderItemMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.fresh.entity.OrderItem>()
                            .eq(com.fresh.entity.OrderItem::getOrderId, o.getId()))
                    .stream().map(this::toOrderItemVO).collect(java.util.stream.Collectors.toList()));
            out.add(vo);
        }
        return out;
    }

    /** 订单状态中文文案（直发看板用，与订单中心同口径） */
    private String statusText(String status) {
        return switch (status == null ? "" : status) {
            case "CREATED" -> "待支付";
            case "PAID" -> "已支付";
            case "SHIPPED" -> "已发货";
            case "DELIVERED" -> "已收货";
            case "COMPLETED" -> "已完成";
            case "CANCELLED" -> "已取消";
            default -> status == null ? "" : status;
        };
    }

    private com.fresh.dto.OrderItemVO toOrderItemVO(com.fresh.entity.OrderItem oi) {
        com.fresh.dto.OrderItemVO vo = new com.fresh.dto.OrderItemVO();
        vo.setId(oi.getId());
        vo.setProductId(oi.getProductId());
        vo.setProductName(oi.getProductName());
        vo.setProductImage(oi.getProductImage());
        vo.setPrice(oi.getPrice());
        vo.setQuantity(oi.getQuantity());
        return vo;
    }

    /** 校验商品归属当前商家 */
    private Product ownedProduct(Long merchantId, Long productId) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            throw new BizException("商品不存在");
        }
        if (!Objects.equals(p.getMerchantId(), merchantId)) {
            throw new BizException("无权操作该商品");
        }
        return p;
    }

    private void applyForm(Product p, MerchantProductForm form) {
        // 服务层兜底：控制器 @Valid 已拦负数库存，这里再防一手（数据导入/内部调用等绕过校验的路径）
        if (form.getStock() != null && form.getStock() < 0) {
            throw new BizException("库存不能为负数");
        }
        // 图片地址白名单：仅允许 /products/<安全文件名>，杜绝 ../ 路径穿越读取项目目录任意文件
        validateImageField(form.getMainImage(), "商品主图");
        validateImageField(form.getImages(), "商品图集");
        p.setName(form.getName());
        p.setSubtitle(form.getSubtitle());
        p.setMainImage(form.getMainImage());
        p.setImages(form.getImages());
        p.setCategoryId(form.getCategoryId());
        p.setPrice(form.getPrice());
        p.setOriginalPrice(form.getOriginalPrice());
        p.setStock(form.getStock() == null ? 0 : form.getStock());
        p.setAlertThreshold(form.getAlertThreshold());
        p.setUnit(form.getUnit());
        p.setSpecWeight(form.getSpecWeight());
        p.setWeightTolerance(form.getWeightTolerance());
        p.setQualityReportUrl(form.getQualityReportUrl());
        p.setQualityReportName(form.getQualityReportName());
        validateReportField(form.getQualityReportUrl(), "质检报告");
        p.setServingTag(form.getServingTag());
        p.setOriginPlace(form.getOriginPlace());
        p.setShelfLifeDays(form.getShelfLifeDays());
        p.setProductionDate(form.getProductionDate());
        p.setExpiryDate(form.getExpiryDate());
        p.setFreshnessLevel(form.getFreshnessLevel());
        p.setColdChainRequired(form.getColdChainRequired() == null ? 0 : form.getColdChainRequired());
        p.setDescription(form.getDescription());
    }

    /** 商品图片地址白名单：仅允许 /products/ 下的安全文件名，杜绝 ../ 路径穿越 */
    private void validateImageField(String img, String fieldName) {
        if (img == null || img.isEmpty()) return;
        if (!IMAGE_URL_PATTERN.matcher(img).matches()) {
            throw new BizException(fieldName + "地址非法（仅支持 /products/ 下的图片）");
        }
    }

    /** 质检报告地址白名单：图片 + PDF（与上传接口支持的格式一致） */
    private void validateReportField(String url, String fieldName) {
        if (url == null || url.isEmpty()) return;
        if (!REPORT_URL_PATTERN.matcher(url).matches()) {
            throw new BizException(fieldName + "地址非法（仅支持 /products/ 下的图片或 PDF）");
        }
    }

    // ---------- 订单 ----------

    @Override
    public Page<OrderVO> pageOrders(Long userId, String status, String orderNo, long page, long size) {
        Long merchantId = resolveMerchantId(userId);
        Page<OrderVO> result = orderService.pageByMerchant(merchantId, status, orderNo, page, size);
        // 待处理售后标记：前端据此在列表中提示「有售后待处理」并禁用发货等动作
        Set<Long> pending = afterSaleService.pendingOrderIds(
                result.getRecords().stream().map(OrderVO::getId).toList());
        result.getRecords().forEach(vo -> vo.setAftersalePending(pending.contains(vo.getId())));
        return result;
    }

    @Override
    public long countOrdersForExport(Long userId, String status) {
        return orderService.countMerchantOrders(resolveMerchantId(userId), status);
    }

    @Override
    public long exportOrdersCsv(Long userId, String status, long maxRows, java.io.OutputStream out) {
        return orderService.exportMerchantOrdersCsv(resolveMerchantId(userId), status, maxRows, out);
    }

    @Override
    public OrderVO orderDetail(Long userId, String orderNo) {
        Long merchantId = resolveMerchantId(userId);
        OrderVO vo = orderService.merchantDetail(merchantId, orderNo);
        vo.setAftersaleTickets(afterSaleService.ticketsOfOrder(vo.getId()));
        vo.setAftersalePending(vo.getAftersaleTickets().stream()
                .anyMatch(t -> "PENDING".equals(t.getStatus())));
        return vo;
    }

    @Override
    public OrderVO redispatchOrder(Long userId, String orderNo) {
        Long merchantId = resolveMerchantId(userId);
        return orderService.redispatch(merchantId, orderNo);
    }

    @Override
    public OrderVO fallbackToPlatform(Long userId, String orderNo) {
        Long merchantId = resolveMerchantId(userId);
        return orderService.fallbackToPlatform(merchantId, orderNo);
    }

    @Override
    public void handleAftersale(Long userId, String ticketNo, String action, String remark) {
        Long merchantId = resolveMerchantId(userId);
        afterSaleService.handleByMerchant(merchantId, ticketNo, action, remark);
    }

    @Override
    public void auditRefund(Long userId, String orderNo, boolean approve, String remark) {
        Long merchantId = resolveMerchantId(userId);
        orderService.auditRefund(merchantId, orderNo, approve, remark);
    }

    @Override
    public void cancelOrder(Long userId, String orderNo, String reason) {
        // 商家隔离与归属校验全部下沉到 orderService.merchantCancel（内部调 merchantDetail）
        Long merchantId = resolveMerchantId(userId);
        orderService.merchantCancel(merchantId, orderNo, reason);
    }

    @Override
    public void recordActualWeight(Long userId, Long orderItemId, Integer actualWeight) {
        if (actualWeight == null || actualWeight <= 0) {
            throw new BizException("实重必须大于 0（克）");
        }
        if (actualWeight > 100000) {
            throw new BizException("实重超出合理范围（≤100kg）");
        }
        OrderItem item = orderItemMapper.selectById(orderItemId);
        if (item == null) {
            throw new BizException("订单明细不存在");
        }
        Order order = orderMapper.selectById(item.getOrderId());
        if (order == null) {
            throw new BizException("订单不存在");
        }
        Long merchantId = resolveMerchantId(userId);
        if (!java.util.Objects.equals(order.getMerchantId(), merchantId)) {
            throw new BizException("无权操作该订单");
        }
        item.setActualWeight(actualWeight);
        orderItemMapper.updateById(item);
    }

    // ---------- 经营概览 ----------

    @Override
    public BusinessOverviewVO overview(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        BusinessOverviewVO vo = new BusinessOverviewVO();

        // 商品统计
        List<Product> products = productMapper.selectList(
                new LambdaQueryWrapper<Product>().eq(Product::getMerchantId, merchantId));
        vo.setTotalProducts((long) products.size());
        vo.setOnSaleProducts(products.stream().filter(p -> Integer.valueOf(1).equals(p.getStatus())).count());
        vo.setLowStockCount(products.stream().filter(p ->
                p.getAlertThreshold() != null && p.getStock() != null && p.getStock() < p.getAlertThreshold()).count());

        // 订单统计
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>().eq(Order::getMerchantId, merchantId));
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        BigDecimal todaySales = BigDecimal.ZERO;
        long todayOrders = 0;
        long pendingShip = 0;
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        for (Order o : orders) {
            statusCounts.merge(o.getStatus(), 1L, Long::sum);
            if (o.getCreatedAt() != null && !o.getCreatedAt().isBefore(todayStart)
                    && PAID_STATUSES.contains(o.getStatus())) {
                todayOrders++;
                if (o.getPayAmount() != null) {
                    todaySales = todaySales.add(o.getPayAmount());
                }
            }
            if ("PAID".equals(o.getStatus())) {
                pendingShip++;
            }
        }
        vo.setTodayOrderCount(todayOrders);
        vo.setTodaySales(todaySales);
        vo.setPendingShipOrders(pendingShip);
        vo.setStatusCounts(statusCounts);
        return vo;
    }

    // ---------- 销售趋势 ----------

    @Override
    public SalesTrendVO salesTrend(Long userId, int days) {
        Long merchantId = resolveMerchantId(userId);
        int n = days <= 0 ? 7 : Math.min(days, 60);
        LocalDate today = LocalDate.now();

        // 预聚合：日期 -> (订单数, 销售额)
        // 注意：销售额必须用 BigDecimal 累加。早期实现用 longValue() 把 12.34 元截成 12 元，
        // 导致趋势图金额系统性偏小（结算数据失真），已修复。
        Map<LocalDate, long[]> agg = new TreeMap<>();
        Map<LocalDate, BigDecimal> amountAgg = new TreeMap<>();
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>().eq(Order::getMerchantId, merchantId));
        for (Order o : orders) {
            if (o.getCreatedAt() == null || !PAID_STATUSES.contains(o.getStatus())) {
                continue;
            }
            LocalDate d = o.getCreatedAt().toLocalDate();
            agg.computeIfAbsent(d, k -> new long[]{0, 0});
            agg.get(d)[0]++;
            if (o.getPayAmount() != null) {
                amountAgg.merge(d, o.getPayAmount(), BigDecimal::add);
            }
        }

        List<String> dates = new ArrayList<>();
        List<Long> orderCounts = new ArrayList<>();
        List<BigDecimal> salesAmounts = new ArrayList<>();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("MM-dd");
        for (int i = n - 1; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            long[] v = agg.getOrDefault(d, new long[]{0, 0});
            dates.add(d.format(fmt));
            orderCounts.add(v[0]);
            salesAmounts.add(amountAgg.getOrDefault(d, BigDecimal.ZERO));
        }
        SalesTrendVO vo = new SalesTrendVO();
        vo.setDates(dates);
        vo.setOrderCounts(orderCounts);
        vo.setSalesAmounts(salesAmounts);
        return vo;
    }

    // ---------- 站外投放渠道读数 ----------

    @Override
    public java.util.Map<String, Object> trafficSources(Long userId, int days) {
        Long merchantId = resolveMerchantId(userId);
        int n = days <= 0 ? 30 : Math.min(days, 90);
        List<Map<String, Object>> rows = orderMapper.trafficSourceRank(merchantId, n);
        long totalOrders = 0L;
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            Object c = r.get("orderCount");
            Object a = r.get("payAmount");
            if (c != null) totalOrders += ((Number) c).longValue();
            if (a != null) totalAmount = totalAmount.add(new BigDecimal(a.toString()));
        }
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("days", n);
        out.put("rows", rows);
        out.put("totalOrders", totalOrders);
        out.put("totalAmount", totalAmount);
        return out;
    }

    // ---------- 私有工具 ----------

    private ProductVO toProductVO(Product p, String categoryName) {
        ProductVO vo = new ProductVO();
        vo.setId(p.getId());
        vo.setName(p.getName());
        vo.setSubtitle(p.getSubtitle());
        vo.setMainImage(p.getMainImage());
        vo.setPrice(p.getPrice());
        vo.setCostPrice(p.getCostPrice());
        vo.setOriginalPrice(p.getOriginalPrice());
        vo.setStock(p.getStock());
        vo.setAlertThreshold(p.getAlertThreshold());
        vo.setUnit(p.getUnit());
        vo.setSpecWeight(p.getSpecWeight());
        vo.setWeightTolerance(p.getWeightTolerance());
        vo.setQualityReportUrl(p.getQualityReportUrl());
        vo.setQualityReportName(p.getQualityReportName());
        vo.setServingTag(p.getServingTag());
        vo.setOriginPlace(p.getOriginPlace());
        vo.setExpiryDate(p.getExpiryDate());
        vo.setFreshnessLevel(p.getFreshnessLevel());
        vo.setTempZone(p.getTempZone());
        vo.setColdChainRequired(p.getColdChainRequired());
        vo.setSales(p.getSales());
        vo.setStatus(p.getStatus());
        vo.setCategoryId(p.getCategoryId());
        vo.setCategoryName(categoryName);
        vo.setMerchantId(p.getMerchantId());
        return vo;
    }

    private String categoryName(Long id) {
        if (id == null) return null;
        Category c = categoryMapper.selectById(id);
        return c != null ? c.getName() : null;
    }

    private Map<Long, String> categoryNames(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return java.util.Collections.emptyMap();
        return categoryMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName, (a, b) -> a));
    }

    // ==================== 评价管理（委托 ReviewService，保持商家数据隔离） ====================

    @Override
    public Page<ReviewAdminVO> pageReviews(Long userId, Integer rating, Integer hasReply, long page, long size) {
        return reviewService.pageByMerchant(userId, rating, hasReply, page, size);
    }

    @Override
    public void replyReview(Long userId, Long reviewId, String content) {
        reviewService.reply(userId, reviewId, content);
    }

    @Override
    public com.fresh.dto.ShopProfileVO shopProfile(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        Merchant m = merchantMapper.selectById(merchantId);
        com.fresh.dto.ShopProfileVO vo = new com.fresh.dto.ShopProfileVO();
        vo.setShopName(m.getShopName());
        vo.setDescription(m.getDescription());
        vo.setLogo(m.getLogo());
        vo.setContactName(m.getContactName());
        vo.setContactPhone(m.getContactPhone());
        vo.setAddress(m.getAddress());
        vo.setLatitude(m.getLatitude());
        vo.setLongitude(m.getLongitude());
        vo.setDeliveryRadiusKm(m.getDeliveryRadiusKm() == null ? new java.math.BigDecimal("10") : m.getDeliveryRadiusKm());
        vo.setHalfHourEnabled(Integer.valueOf(1).equals(m.getHalfHourEnabled()));
        vo.setColdChainCertified(Integer.valueOf(1).equals(m.getColdChainCertified()));
        vo.setAuditStatus(m.getAuditStatus());
        vo.setAuditRemark(m.getAuditRemark());
        return vo;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void updateShopProfile(Long userId, com.fresh.dto.ShopProfileForm form) {
        Long merchantId = resolveMerchantId(userId);
        Merchant m = merchantMapper.selectById(merchantId);
        String phone = form.getContactPhone() == null ? "" : form.getContactPhone().trim();
        if (!phone.isEmpty() && !phone.matches("^1[3-9]\\d{9}$")) {
            throw new BizException("联系电话需为 11 位手机号");
        }
        java.math.BigDecimal radius = form.getDeliveryRadiusKm() == null
                ? (m.getDeliveryRadiusKm() == null ? new java.math.BigDecimal("10") : m.getDeliveryRadiusKm())
                : form.getDeliveryRadiusKm();
        if (radius.compareTo(new java.math.BigDecimal("1")) < 0
                || radius.compareTo(new java.math.BigDecimal("50")) > 0) {
            throw new BizException("配送半径需在 1-50 公里之间");
        }
        java.math.BigDecimal lat = form.getLatitude();
        java.math.BigDecimal lng = form.getLongitude();
        if (lat != null && (lat.compareTo(new java.math.BigDecimal("-90")) < 0
                || lat.compareTo(new java.math.BigDecimal("90")) > 0)) {
            throw new BizException("纬度需在 -90~90 之间");
        }
        if (lng != null && (lng.compareTo(new java.math.BigDecimal("-180")) < 0
                || lng.compareTo(new java.math.BigDecimal("180")) > 0)) {
            throw new BizException("经度需在 -180~180 之间");
        }
        // 没填坐标时按地址高德解析（失败不阻断：可留空或手填）
        if (lat == null || lng == null) {
            var point = amapWebService.geocode(form.getAddress());
            // 区县级结果只给行政区中心点，不能当门店坐标用
            if (point != null && point.hasCoordinate()) {
                lat = java.math.BigDecimal.valueOf(point.latitude());
                lng = java.math.BigDecimal.valueOf(point.longitude());
            }
        }
        m.setShopName(form.getShopName().trim());
        m.setDescription(form.getDescription() == null ? "" : form.getDescription().trim());
        if (form.getContactName() != null && !form.getContactName().isBlank()) {
            m.setContactName(form.getContactName().trim());
        }
        m.setContactPhone(phone.isEmpty() ? null : phone);
        m.setAddress(form.getAddress().trim());
        m.setDeliveryRadiusKm(radius);
        if (lat != null && lng != null) {
            m.setLatitude(lat);
            m.setLongitude(lng);
        }
        merchantMapper.updateById(m);
    }

    @Override
    public DeliverySettingsVO deliverySettings(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        Merchant m = merchantMapper.selectById(merchantId);
        DeliverySettingsVO vo = new DeliverySettingsVO();
        vo.setHalfHourEnabled(Integer.valueOf(1).equals(m.getHalfHourEnabled()));
        vo.setBusinessStart(m.getBusinessStart());
        vo.setBusinessEnd(m.getBusinessEnd());
        vo.setDeliveryChannel("PLATFORM".equals(m.getDeliveryChannel()) ? "PLATFORM" : "SELF");
        // 演示环境平台运力在线；真实部署下此处应反映第三方配送平台（达达等）的实时连通性
        vo.setPlatformOnline(true);
        // 接入的平台供应商（mock 达达）：商家后台展示「哪家平台 + 接入方式 + 今日发单量」，
        // 与演示站 mock 的 delivery-settings.platformProvider 字段对齐（双端一致）
        DeliverySettingsVO.PlatformProvider provider = new DeliverySettingsVO.PlatformProvider();
        provider.setCode("DADA");
        provider.setName("达达快送");
        provider.setMode("模拟接入");
        provider.setOnline(true);
        provider.setTodayDispatched(platformShipmentMapper.selectCount(
                new LambdaQueryWrapper<com.fresh.entity.PlatformShipment>()
                        .eq(com.fresh.entity.PlatformShipment::getMerchantId, merchantId)
                        .ge(com.fresh.entity.PlatformShipment::getDispatchedAt, LocalDate.now().atStartOfDay())));
        vo.setPlatformProvider(provider);
        return vo;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void updateDeliverySettings(Long userId, DeliverySettingsForm form) {
        Long merchantId = resolveMerchantId(userId);
        Merchant m = merchantMapper.selectById(merchantId);
        m.setHalfHourEnabled(Boolean.TRUE.equals(form.getHalfHourEnabled()) ? 1 : 0);
        if (form.getBusinessStart() != null) {
            m.setBusinessStart(form.getBusinessStart());
        }
        if (form.getBusinessEnd() != null) {
            m.setBusinessEnd(form.getBusinessEnd());
        }
        // 配送运力渠道（市场化运力对接）：SELF-自有运力 PLATFORM-平台运力，非法值拒绝
        if (form.getDeliveryChannel() != null && !form.getDeliveryChannel().isBlank()) {
            if (!"SELF".equals(form.getDeliveryChannel()) && !"PLATFORM".equals(form.getDeliveryChannel())) {
                throw new BizException("配送运力渠道仅支持 SELF（自有运力）或 PLATFORM（平台运力）");
            }
            m.setDeliveryChannel(form.getDeliveryChannel());
        }
        merchantMapper.updateById(m);
    }

    /* ---------- 4c 单均履约成本核算（即时零售时效体验闭环） ---------- */

    /** 配送基础成本（干线 + 末端骑手，¥/单） */
    private static final BigDecimal COST_DELIVERY_BASE = new BigDecimal("4.00");
    /** 冷链温控附加成本（¥/冷链单） */
    private static final BigDecimal COST_COLD_CHAIN = new BigDecimal("3.00");
    /** 包装成本（保温箱 + 冰袋，¥/单） */
    private static final BigDecimal COST_PACKAGING = new BigDecimal("1.50");

    @Autowired
    private com.fresh.mapper.PaymentMapper paymentMapper;

    @Override
    public FulfillmentCostVO fulfillmentCost(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        LocalDateTime from = LocalDateTime.now().minusDays(30);
        // 窗口内已支付订单（含后续状态；取消未支付单不产生履约成本）
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getMerchantId, merchantId)
                .isNotNull(Order::getPayTime)
                .ge(Order::getPayTime, from));
        FulfillmentCostVO vo = new FulfillmentCostVO();
        vo.setWindowDays(30);
        vo.setOrderCount((long) orders.size());
        BigDecimal gmv = BigDecimal.ZERO;
        for (Order o : orders) {
            gmv = gmv.add(nz(o.getPayAmount()));
        }
        vo.setGmv(gmv.setScale(2, java.math.RoundingMode.HALF_UP));

        // 冷链判定：订单任一行商品的 coldChainRequired=1
        Map<Long, Boolean> coldByOrder = new java.util.HashMap<>();
        if (!orders.isEmpty()) {
            List<Long> orderIds = orders.stream().map(Order::getId).toList();
            List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .in(OrderItem::getOrderId, orderIds));
            List<Long> productIds = items.stream().map(OrderItem::getProductId)
                    .filter(Objects::nonNull).distinct().toList();
            Map<Long, Integer> coldByProduct = productIds.isEmpty() ? Map.of()
                    : productMapper.selectBatchIds(productIds).stream().collect(
                            Collectors.toMap(Product::getId, p -> p.getColdChainRequired() == null ? 0 : p.getColdChainRequired()));
            for (OrderItem it : items) {
                Integer cold = coldByProduct.get(it.getProductId());
                if (cold != null && cold == 1) {
                    coldByOrder.put(it.getOrderId(), Boolean.TRUE);
                }
            }
        }

        // SLA 赔付（真实发生额）：COMP 前缀补偿单挂在本店订单上，refundTime 在窗口内
        Map<Long, BigDecimal> compByOrder = new java.util.HashMap<>();
        if (!orders.isEmpty()) {
            List<Long> orderIds = orders.stream().map(Order::getId).toList();
            List<com.fresh.entity.Payment> comps = paymentMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.Payment>()
                            .in(com.fresh.entity.Payment::getOrderId, orderIds)
                            .likeRight(com.fresh.entity.Payment::getPayNo, "COMP")
                            .ge(com.fresh.entity.Payment::getRefundTime, from));
            for (com.fresh.entity.Payment c : comps) {
                compByOrder.merge(c.getOrderId(), nz(c.getRefundAmount()), BigDecimal::add);
            }
        }

        BigDecimal delivery = BigDecimal.ZERO;
        BigDecimal coldCost = BigDecimal.ZERO;
        BigDecimal pack = BigDecimal.ZERO;
        BigDecimal comp = BigDecimal.ZERO;
        long coldOrders = 0;
        long compOrders = 0;
        // 近 7 天趋势聚合：date -> [orderCount, totalCost]
        Map<LocalDate, BigDecimal[]> trend = new TreeMap<>();
        LocalDate today = LocalDate.now();
        for (Order o : orders) {
            BigDecimal c = COST_DELIVERY_BASE.add(COST_PACKAGING);
            if (coldByOrder.containsKey(o.getId())) {
                c = c.add(COST_COLD_CHAIN);
                coldOrders++;
            }
            BigDecimal oc = compByOrder.get(o.getId());
            if (oc != null && oc.signum() > 0) {
                c = c.add(oc);
                comp = comp.add(oc);
                compOrders++;
            }
            delivery = delivery.add(COST_DELIVERY_BASE);
            pack = pack.add(COST_PACKAGING);
            if (coldByOrder.containsKey(o.getId())) {
                coldCost = coldCost.add(COST_COLD_CHAIN);
            }
            if (o.getPayTime() != null) {
                LocalDate d = o.getPayTime().toLocalDate();
                if (!d.isBefore(today.minusDays(6))) {
                    BigDecimal[] cell = trend.computeIfAbsent(d, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                    cell[0] = cell[0].add(BigDecimal.ONE);
                    cell[1] = cell[1].add(c);
                }
            }
        }
        BigDecimal total = delivery.add(coldCost).add(pack).add(comp);
        vo.setDeliveryCost(delivery.setScale(2, java.math.RoundingMode.HALF_UP));
        vo.setColdChainCost(coldCost.setScale(2, java.math.RoundingMode.HALF_UP));
        vo.setPackagingCost(pack.setScale(2, java.math.RoundingMode.HALF_UP));
        vo.setCompensationCost(comp.setScale(2, java.math.RoundingMode.HALF_UP));
        vo.setTotalCost(total.setScale(2, java.math.RoundingMode.HALF_UP));
        vo.setColdChainOrders(coldOrders);
        vo.setCompensationOrders(compOrders);
        vo.setAvgCost(orders.isEmpty() ? BigDecimal.ZERO
                : total.divide(BigDecimal.valueOf(orders.size()), 2, java.math.RoundingMode.HALF_UP));
        vo.setCostRatio(gmv.signum() <= 0 ? BigDecimal.ZERO
                : total.multiply(BigDecimal.valueOf(100)).divide(gmv, 1, java.math.RoundingMode.HALF_UP));
        List<FulfillmentCostVO.DailyCost> trendList = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            FulfillmentCostVO.DailyCost dc = new FulfillmentCostVO.DailyCost();
            dc.setDate(d.toString());
            BigDecimal[] cell = trend.get(d);
            long cnt = cell == null ? 0 : cell[0].longValue();
            BigDecimal cost = cell == null ? BigDecimal.ZERO : cell[1];
            dc.setOrderCount(cnt);
            dc.setTotalCost(cost.setScale(2, java.math.RoundingMode.HALF_UP));
            dc.setAvgCost(cnt == 0 ? BigDecimal.ZERO
                    : cost.divide(BigDecimal.valueOf(cnt), 2, java.math.RoundingMode.HALF_UP));
            trendList.add(dc);
        }
        vo.setTrend(trendList);
        return vo;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
