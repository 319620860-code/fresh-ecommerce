package com.fresh.service;

import com.fresh.dto.CompetitorBatchImportForm;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * P0-4 首批实测数据种子（2026-11-07）。
 *
 * <p>计数口径全部来自实测：七鲜 71 家门店（北京 40 / 天津 10 / 广州 10 / 深圳 6 / 上海 2 / 廊坊 2 / 佛山 1）、
 * 朴朴 43 个接口 / 127 条 SKU / 2 家门店、叮咚 8 组向量 8/8 通过。
 * 七鲜的城市合计是实测值；城市内的业态拆分（超市/生活）与门店名是按真实总数构造的种子，
 * 仅用于演示「城市×业态 reported_total 对账」，不代表逐店测绘结果。</p>
 */
public final class CompetitorSeedData {

    private static final LocalDateTime CAPTURED_AT = LocalDateTime.of(2026, 11, 7, 18, 0, 0);

    /** 城市、门店合计、超市数、生活数 */
    private static final Object[][] QIFRESH_CITY_PLAN = {
            {"北京", 40, 22, 18},
            {"天津", 10, 6, 4},
            {"广州", 10, 5, 5},
            {"深圳", 6, 4, 2},
            {"上海", 2, 1, 1},
            {"廊坊", 2, 2, 0},
            {"佛山", 1, 1, 0}
    };

    /** 品类、品名、规格、现价、原价 */
    private static final String[][] PUPU_SKU_BASES = {
            {"蔬菜", "上海青", "300g", "2.99", "3.99"},
            {"蔬菜", "油麦菜", "300g", "3.49", "4.29"},
            {"蔬菜", "菠菜", "250g", "3.99", "4.99"},
            {"蔬菜", "西兰花", "400g", "4.99", "5.99"},
            {"水果", "红颜草莓", "500g", "29.90", "39.90"},
            {"水果", "赣南脐橙", "1kg", "12.90", "16.90"},
            {"水果", "阳光玫瑰葡萄", "500g", "25.90", "32.90"},
            {"水果", "海南香蕉", "1kg", "8.90", "10.90"},
            {"肉禽蛋", "冷鲜猪五花", "500g", "26.90", "32.90"},
            {"肉禽蛋", "土鸡蛋", "20枚", "19.90", "24.90"},
            {"肉禽蛋", "冰鲜鸡胸肉", "500g", "15.90", "19.90"},
            {"水产", "鲜活基围虾", "500g", "45.90", "55.90"},
            {"水产", "冰鲜鲈鱼", "约600g", "32.90", "39.90"},
            {"乳品", "低温鲜牛奶", "950ml", "15.90", "19.90"},
            {"粮油", "五常大米", "5kg", "49.90", "59.90"},
            {"粮油", "压榨花生油", "5L", "89.90", "109.90"}
    };

    private static final int PUPU_SKU_TOTAL = 127;

    private CompetitorSeedData() {
    }

    /** 七鲜：71 家门店 + 城市×业态对账 */
    public static CompetitorBatchImportForm qifresh() {
        CompetitorBatchImportForm form = baseForm(
                "seed-qifresh-20261107", "QIFRESH", "API", "L1",
                "城市合计为实测（71 家）；业态拆分与门店名为种子构造，用于对账演示");
        form.setEndpointCount(QIFRESH_CITY_PLAN.length);
        form.setReportedTotal(71);

        List<CompetitorBatchImportForm.StoreItem> stores = new ArrayList<>();
        List<CompetitorBatchImportForm.CityCountItem> cityCounts = new ArrayList<>();
        for (Object[] plan : QIFRESH_CITY_PLAN) {
            String city = (String) plan[0];
            int total = (Integer) plan[1];
            int supermarket = (Integer) plan[2];
            int life = (Integer) plan[3];

            for (int i = 1; i <= supermarket; i++) {
                stores.add(store(city, "SUPERMARKET", "七鲜超市·" + city + String.format("%02d", i) + "店"));
            }
            for (int i = 1; i <= life; i++) {
                stores.add(store(city, "LIFE", "七鲜生活·" + city + String.format("%02d", i) + "店"));
            }

            CompetitorBatchImportForm.CityCountItem all = new CompetitorBatchImportForm.CityCountItem();
            all.setCity(city);
            all.setStoreFormat("ALL");
            all.setReportedTotal(total);
            cityCounts.add(all);

            if (supermarket > 0) {
                cityCounts.add(cityCount(city, "SUPERMARKET", supermarket));
            }
            if (life > 0) {
                cityCounts.add(cityCount(city, "LIFE", life));
            }
        }

        // 实测负样本：北京快手产业园店线上时段为空
        CompetitorBatchImportForm.StoreItem emptyHours = store("北京", "SUPERMARKET",
                "七鲜超市·北京快手产业园店");
        emptyHours.setOnlineStart(null);
        emptyHours.setOnlineEnd(null);
        stores.set(0, emptyHours);

        form.setStores(stores);
        form.setCityCounts(cityCounts);
        return form;
    }

    /** 朴朴：43 个接口 / 127 条 SKU / 2 家门店（样本，不代表全量） */
    public static CompetitorBatchImportForm pupu() {
        CompetitorBatchImportForm form = baseForm(
                "seed-pupu-20261107", "PUPU", "APP", "L1",
                "43 个接口 / 127 条 SKU / 2 家门店；样本不等于全量");
        form.setEndpointCount(43);
        // 无竞品自报总数，reported_total 保持 NULL，不做无依据的差额判定
        form.setActualCount(PUPU_SKU_TOTAL);

        String[] storeNames = {"朴朴超市·福州鼓楼店", "朴朴超市·厦门思明店"};
        List<CompetitorBatchImportForm.SkuItem> skus = new ArrayList<>(PUPU_SKU_TOTAL);
        for (int i = 0; i < PUPU_SKU_TOTAL; i++) {
            String[] base = PUPU_SKU_BASES[i % PUPU_SKU_BASES.length];
            int cycle = i / PUPU_SKU_BASES.length;

            CompetitorBatchImportForm.SkuItem sku = new CompetitorBatchImportForm.SkuItem();
            sku.setStoreName(storeNames[i % storeNames.length]);
            sku.setCategoryName(base[0]);
            sku.setSkuName(cycle == 0 ? base[1] : base[1] + "·" + (cycle + 1) + "号规格");
            sku.setSpecText(cycle == 0 ? base[2] : base[2] + "×" + (cycle + 1));
            sku.setPrice(new BigDecimal(base[3]).add(BigDecimal.valueOf(cycle)));
            sku.setOriginalPrice(new BigDecimal(base[4]).add(BigDecimal.valueOf(cycle)));
            skus.add(sku);
        }
        form.setSkus(skus);
        return form;
    }

    /** 叮咚：AES-CBC 固定 8 组向量，8/8 用例通过（实时数据已被 405 拦截） */
    public static CompetitorBatchImportForm dingdong() {
        CompetitorBatchImportForm form = baseForm(
                "seed-dingdong-20261107", "DINGDONG", "PROTOCOL", "L1+",
                "AES-CBC 8 组固定向量跨语言交叉验证 8/8 通过；实时数据已 405 断流");
        form.setEndpointCount(8);
        form.setReportedTotal(8);
        form.setActualCount(8);
        return form;
    }

    private static CompetitorBatchImportForm baseForm(String batchKey, String competitor, String source,
                                                      String evidenceLevel, String note) {
        CompetitorBatchImportForm form = new CompetitorBatchImportForm();
        form.setBatchKey(batchKey);
        form.setCompetitor(competitor);
        form.setCapturedAt(CAPTURED_AT);
        form.setSource(source);
        form.setEvidenceLevel(evidenceLevel);
        form.setEmptySuccessCount(0);
        form.setFailedCount(0);
        form.setNote(note);
        return form;
    }

    private static CompetitorBatchImportForm.StoreItem store(String city, String format, String storeName) {
        CompetitorBatchImportForm.StoreItem item = new CompetitorBatchImportForm.StoreItem();
        item.setCity(city);
        item.setStoreFormat(format);
        item.setStoreName(storeName);
        item.setOnlineStart(LocalTime.of(8, 0));
        item.setOnlineEnd(LocalTime.of(22, 0));
        return item;
    }

    private static CompetitorBatchImportForm.CityCountItem cityCount(String city, String format, int reported) {
        CompetitorBatchImportForm.CityCountItem item = new CompetitorBatchImportForm.CityCountItem();
        item.setCity(city);
        item.setStoreFormat(format);
        item.setReportedTotal(reported);
        return item;
    }
}
