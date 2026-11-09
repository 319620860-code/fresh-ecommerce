package com.fresh.common;

import java.util.Map;

/**
 * 行政区划一致性兜底（与镜像 routes/user.js 的 CITY_PROVINCE / regionConflict / reconcileRegion 同口径）。
 *
 * <p>高德 geocode 可能因配额、网络或自相矛盾的检索串失败，此时只靠结构化行政区校准
 * 会把「北京市 + 成都 + 双流」原样落库，而冷链判定只看市 + 区，仍报「成都市近郊覆盖」。
 * 这里按城市反查所属省级行政区纠正 province（不改 city/district，下游判定兼容简称），
 * 并对存量地址做幂等自愈，保证页面不会再出现「北京市 成都」这种组合。</p>
 *
 * <p>只判已收录城市，未收录的自由填写不误伤。</p>
 */
public final class RegionConsistency {

    private RegionConsistency() {
    }

    private static final Map<String, String> CITY_PROVINCE = Map.ofEntries(
            Map.entry("北京", "北京市"), Map.entry("上海", "上海市"),
            Map.entry("天津", "天津市"), Map.entry("重庆", "重庆市"),
            Map.entry("成都", "四川省"), Map.entry("绵阳", "四川省"), Map.entry("德阳", "四川省"),
            Map.entry("宜宾", "四川省"), Map.entry("南充", "四川省"), Map.entry("泸州", "四川省"),
            Map.entry("乐山", "四川省"), Map.entry("眉山", "四川省"),
            Map.entry("广州", "广东省"), Map.entry("深圳", "广东省"), Map.entry("东莞", "广东省"),
            Map.entry("佛山", "广东省"), Map.entry("珠海", "广东省"), Map.entry("中山", "广东省"),
            Map.entry("惠州", "广东省"),
            Map.entry("杭州", "浙江省"), Map.entry("宁波", "浙江省"), Map.entry("温州", "浙江省"),
            Map.entry("嘉兴", "浙江省"), Map.entry("绍兴", "浙江省"), Map.entry("金华", "浙江省"),
            Map.entry("南京", "江苏省"), Map.entry("苏州", "江苏省"), Map.entry("无锡", "江苏省"),
            Map.entry("常州", "江苏省"), Map.entry("徐州", "江苏省"), Map.entry("南通", "江苏省"),
            Map.entry("扬州", "江苏省"),
            Map.entry("武汉", "湖北省"), Map.entry("宜昌", "湖北省"), Map.entry("襄阳", "湖北省"),
            Map.entry("荆州", "湖北省"),
            Map.entry("西安", "陕西省"), Map.entry("咸阳", "陕西省"), Map.entry("宝鸡", "陕西省"),
            Map.entry("榆林", "陕西省"),
            Map.entry("郑州", "河南省"), Map.entry("洛阳", "河南省"), Map.entry("开封", "河南省"),
            Map.entry("新乡", "河南省"), Map.entry("南阳", "河南省"),
            Map.entry("济南", "山东省"), Map.entry("青岛", "山东省"), Map.entry("烟台", "山东省"),
            Map.entry("潍坊", "山东省"), Map.entry("临沂", "山东省"), Map.entry("淄博", "山东省"),
            Map.entry("长沙", "湖南省"), Map.entry("株洲", "湖南省"), Map.entry("湘潭", "湖南省"),
            Map.entry("衡阳", "湖南省"), Map.entry("岳阳", "湖南省"),
            Map.entry("合肥", "安徽省"), Map.entry("芜湖", "安徽省"), Map.entry("蚌埠", "安徽省"),
            Map.entry("阜阳", "安徽省"),
            Map.entry("福州", "福建省"), Map.entry("厦门", "福建省"), Map.entry("泉州", "福建省"),
            Map.entry("莆田", "福建省"), Map.entry("漳州", "福建省"),
            Map.entry("南昌", "江西省"), Map.entry("九江", "江西省"), Map.entry("赣州", "江西省"),
            Map.entry("上饶", "江西省"),
            Map.entry("石家庄", "河北省"), Map.entry("唐山", "河北省"), Map.entry("秦皇岛", "河北省"),
            Map.entry("邯郸", "河北省"), Map.entry("保定", "河北省"), Map.entry("廊坊", "河北省"),
            Map.entry("太原", "山西省"), Map.entry("大同", "山西省"), Map.entry("临汾", "山西省"),
            Map.entry("运城", "山西省"),
            Map.entry("沈阳", "辽宁省"), Map.entry("大连", "辽宁省"), Map.entry("鞍山", "辽宁省"),
            Map.entry("锦州", "辽宁省"),
            Map.entry("长春", "吉林省"), Map.entry("吉林", "吉林省"),
            Map.entry("哈尔滨", "黑龙江省"), Map.entry("齐齐哈尔", "黑龙江省"),
            Map.entry("大庆", "黑龙江省"), Map.entry("牡丹江", "黑龙江省"),
            Map.entry("昆明", "云南省"), Map.entry("大理", "云南省"), Map.entry("曲靖", "云南省"),
            Map.entry("玉溪", "云南省"),
            Map.entry("贵阳", "贵州省"), Map.entry("遵义", "贵州省"), Map.entry("六盘水", "贵州省"),
            Map.entry("南宁", "广西壮族自治区"), Map.entry("桂林", "广西壮族自治区"),
            Map.entry("柳州", "广西壮族自治区"), Map.entry("北海", "广西壮族自治区"),
            Map.entry("海口", "海南省"), Map.entry("三亚", "海南省"), Map.entry("儋州", "海南省"),
            Map.entry("兰州", "甘肃省"), Map.entry("天水", "甘肃省"), Map.entry("酒泉", "甘肃省"),
            Map.entry("西宁", "青海省"), Map.entry("海东", "青海省"),
            Map.entry("银川", "宁夏回族自治区"), Map.entry("吴忠", "宁夏回族自治区"),
            Map.entry("呼和浩特", "内蒙古自治区"), Map.entry("包头", "内蒙古自治区"),
            Map.entry("鄂尔多斯", "内蒙古自治区"),
            Map.entry("乌鲁木齐", "新疆维吾尔自治区"), Map.entry("喀什", "新疆维吾尔自治区"),
            Map.entry("拉萨", "西藏自治区"), Map.entry("日喀则", "西藏自治区"),
            Map.entry("台北", "台湾省"), Map.entry("高雄", "台湾省"),
            Map.entry("台中", "台湾省"), Map.entry("台南", "台湾省"),
            Map.entry("香港", "香港特别行政区"), Map.entry("澳门", "澳门特别行政区"));

    /** 去掉省级/市级/区级后缀，便于「四川省」与「四川」、「成都市」与「成都」比较 */
    public static String stripRegion(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().replaceAll("(维吾尔自治区|壮族自治区|回族自治区|特别行政区|自治区|省|市|区|县)$", "");
    }

    /** 省与市是否矛盾（只判已收录城市，未收录的自由填写不误伤） */
    public static boolean conflict(String province, String city) {
        String expected = provinceOf(city);
        return expected != null && province != null && !province.isBlank()
                && !stripRegion(expected).equals(stripRegion(province));
    }

    /** 城市所属省级行政区；未收录返回 null */
    public static String provinceOf(String city) {
        return CITY_PROVINCE.get(stripRegion(city));
    }

    /** 矛盾时给用户看的一句话（与镜像 /api/addresses/cold-chain 的 reason 同文案） */
    public static String conflictMessage(String province, String city) {
        return "所在地区不一致：" + city + "属于" + provinceOf(city) + "，不是" + province;
    }
}
