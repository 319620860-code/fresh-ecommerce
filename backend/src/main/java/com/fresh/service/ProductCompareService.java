package com.fresh.service;

import com.fresh.common.BizException;
import com.fresh.entity.Category;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 商品参数对比（只读，2-4 件）：按列返回商品信息，按行返回参数并标记「有差异」，
 * 前端直接高亮差异行。对标山姆 ProductParamsPk。
 */
@Service
public class ProductCompareService {

    private static final int MIN = 2;
    private static final int MAX = 4;

    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private MerchantMapper merchantMapper;

    public Map<String, Object> compare(String idsParam) {
        List<Long> ids = parseIds(idsParam);
        List<Product> found = productMapper.selectBatchIds(ids);
        Map<Long, Product> byId = new HashMap<>();
        for (Product p : found) {
            byId.put(p.getId(), p);
        }
        List<Product> products = new ArrayList<>();
        for (Long id : ids) {
            Product p = byId.get(id);
            if (p == null) {
                throw new BizException("商品不存在");
            }
            products.add(p);
        }

        Set<Long> catIds = new LinkedHashSet<>();
        Set<Long> merchantIds = new LinkedHashSet<>();
        for (Product p : products) {
            if (p.getCategoryId() != null) {
                catIds.add(p.getCategoryId());
            }
            if (p.getMerchantId() != null) {
                merchantIds.add(p.getMerchantId());
            }
        }
        Map<Long, String> catNames = new HashMap<>();
        if (!catIds.isEmpty()) {
            for (Category c : categoryMapper.selectBatchIds(catIds)) {
                catNames.put(c.getId(), c.getName());
            }
        }
        Map<Long, String> shopNames = new HashMap<>();
        if (!merchantIds.isEmpty()) {
            for (Merchant m : merchantMapper.selectBatchIds(merchantIds)) {
                shopNames.put(m.getId(), m.getShopName());
            }
        }

        List<Map<String, Object>> columns = new ArrayList<>();
        for (Product p : products) {
            Map<String, Object> col = new LinkedHashMap<>();
            col.put("id", p.getId());
            col.put("name", p.getName());
            col.put("mainImage", p.getMainImage());
            col.put("onSale", p.getStatus() != null && p.getStatus() == 1);
            col.put("price", money(p.getPrice()));
            col.put("originalPrice", p.getOriginalPrice() == null ? "—" : money(p.getOriginalPrice()));
            col.put("originPlace", blankToDash(p.getOriginPlace()));
            col.put("categoryName", p.getCategoryId() == null ? "—"
                    : catNames.getOrDefault(p.getCategoryId(), "—"));
            col.put("shelfLife", (p.getShelfLifeDays() == null || p.getShelfLifeDays() <= 0)
                    ? "—" : p.getShelfLifeDays() + " 天");
            col.put("levelText", levelText(p.getFreshnessLevel()));
            col.put("spec", p.getSpecWeight() == null || p.getSpecWeight() <= 0
                    ? "—" : p.getSpecWeight() + "g");
            col.put("unit", blankToDash(p.getUnit()));
            col.put("coldChain", p.getColdChainRequired() != null && p.getColdChainRequired() == 1 ? "是" : "否");
            col.put("servingTag", servingText(p.getServingTag()));
            col.put("sales", (p.getSales() == null ? 0 : p.getSales()) + " 件");
            col.put("stock", (p.getStock() == null ? 0 : p.getStock()) + " 件");
            col.put("merchantName", p.getMerchantId() == null ? "—"
                    : shopNames.getOrDefault(p.getMerchantId(), "—"));
            columns.add(col);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("price", "价格", columns));
        rows.add(row("originalPrice", "原价", columns));
        rows.add(row("originPlace", "产地", columns));
        rows.add(row("categoryName", "分类", columns));
        rows.add(row("shelfLife", "保质期", columns));
        rows.add(row("levelText", "温层", columns));
        rows.add(row("spec", "规格", columns));
        rows.add(row("unit", "计价单位", columns));
        rows.add(row("coldChain", "冷链配送", columns));
        rows.add(row("servingTag", "适吃场景", columns));
        rows.add(row("sales", "销量", columns));
        rows.add(row("stock", "库存", columns));
        rows.add(row("merchantName", "所属商家", columns));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("products", columns);
        data.put("rows", rows);
        return data;
    }

    /** ids 解析：2-4 件、去重、非法即拒 */
    private static List<Long> parseIds(String idsParam) {
        if (idsParam == null || idsParam.trim().isEmpty()) {
            throw new BizException("请选择 2-4 件商品进行对比");
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (String part : idsParam.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) {
                continue;
            }
            long id;
            try {
                id = Long.parseLong(s);
            } catch (NumberFormatException e) {
                throw new BizException("商品参数不合法");
            }
            if (id > 0) {
                ids.add(id);
            }
        }
        if (ids.size() < MIN || ids.size() > MAX) {
            throw new BizException("请选择 2-4 件商品进行对比");
        }
        return new ArrayList<>(ids);
    }

    private static Map<String, Object> row(String key, String label, List<Map<String, Object>> columns) {
        List<String> values = new ArrayList<>();
        for (Map<String, Object> col : columns) {
            values.add(String.valueOf(col.get(key)));
        }
        long distinct = values.stream().distinct().count();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", key);
        row.put("label", label);
        row.put("values", values);
        row.put("diff", distinct > 1);
        return row;
    }

    private static String money(BigDecimal v) {
        return "¥" + (v == null ? "0.00" : v.setScale(2, RoundingMode.HALF_UP).toPlainString());
    }

    private static String blankToDash(String s) {
        return s == null || s.trim().isEmpty() ? "—" : s;
    }

    private static String servingText(String tag) {
        if (tag == null || tag.trim().isEmpty()) {
            return "—";
        }
        return "SMALL".equals(tag) ? "一人份小包装" : "家庭装";
    }

    private static String levelText(String level) {
        if ("FROZEN".equals(level)) {
            return "冷冻";
        }
        if ("COLD".equals(level)) {
            return "冰鲜";
        }
        return "生鲜";
    }
}
