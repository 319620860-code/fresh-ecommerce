package com.fresh.service.image;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 商品图合成参数（全部可配，禁止代码里随机）。
 *
 * <p>按场景预设区分：海鲜案板 / 默认场景 / 白底。接触阴影、投影偏移、模糊、不透明度、
 * 羽化、环境反射色都在预设里，切换场景不改代码。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "image")
public class ProductImageSettings {

    private Map<String, Preset> presets = new LinkedHashMap<>();

    /** 取预设：优先精确 key，其次 default，最后内置海鲜案板默认值 */
    public Preset presetFor(String key) {
        if (StringUtils.hasText(key)) {
            Preset p = presets.get(key);
            if (p != null) {
                return p;
            }
        }
        Preset d = presets.get("default");
        if (d != null) {
            return d;
        }
        return "seafood".equalsIgnoreCase(key) ? seafoodPreset() : defaultPreset();
    }

    public static Preset seafoodPreset() {
        Preset p = defaultPreset();
        p.setSurfaceY(0.92);
        p.setSubjectWidthScale(0.76);
        p.setSubjectHeightScale(0.60);
        p.setPerspectiveBottomGain(1.04);
        p.setCastOffsetX(0.050);
        p.setCastOffsetY(0.008);
        p.setCastBlur(26);
        p.setCastOpacity(0.32);
        p.setCastHeight(0.20);
        p.setContactHeight(0.05);
        p.setContactBlur(6);
        p.setContactOpacity(0.56);
        p.setFeatherPx(1.6);
        p.setAmbientColor("#E9DCC6");
        p.setAmbientOpacity(0.16);
        p.setKeepLargestOnly(true);
        p.setMinComponentRatio(0.10);
        p.setAlphaFloor(60);
        p.setAlphaCeil(180);
        return p;
    }

    public static Preset defaultPreset() {
        Preset p = new Preset();
        p.setSurfaceY(0.82);
        p.setSubjectWidthScale(0.72);
        p.setSubjectHeightScale(0.68);
        p.setPerspectiveBottomGain(1.03);
        p.setCastOffsetX(0.055);
        p.setCastOffsetY(0.012);
        p.setCastBlur(20);
        p.setCastOpacity(0.22);
        p.setCastHeight(0.32);
        p.setContactHeight(0.07);
        p.setContactBlur(6);
        p.setContactOpacity(0.46);
        p.setFeatherPx(1.5);
        p.setAmbientColor("#E8DCC8");
        p.setAmbientOpacity(0.14);
        p.setKeepLargestOnly(true);
        p.setMinComponentRatio(0.10);
        p.setAlphaFloor(60);
        p.setAlphaCeil(180);
        return p;
    }

    @Data
    public static class Preset {
        /** 主体底边落在画布高度的比例（底板平面） */
        private double surfaceY = 0.82;
        /** 主体最大宽度占画布比例 */
        private double subjectWidthScale = 0.78;
        /** 主体最大高度占画布比例（还受 surfaceY 与 8% 顶边距约束） */
        private double subjectHeightScale = 0.72;
        /** 底部透视放大系数（1.0 表示不放大） */
        private double perspectiveBottomGain = 1.03;

        /** 投影相对画布宽度的水平偏移（向右为正） */
        private double castOffsetX = 0.055;
        /** 投影相对画布高度的垂直偏移 */
        private double castOffsetY = 0.012;
        /** 投影模糊半径（像素，实际按降采样近似） */
        private double castBlur = 18;
        /** 投影不透明度 0–1 */
        private double castOpacity = 0.20;
        /** 投影高度占主体高度比例 */
        private double castHeight = 0.34;

        /** 接触阴影厚度占主体高度比例（沿每列底边向下延伸） */
        private double contactHeight = 0.07;
        /** 接触阴影模糊半径 */
        private double contactBlur = 5;
        /** 接触阴影不透明度（应明显深于投影） */
        private double contactOpacity = 0.50;

        /** 抠图边缘羽化像素（1–2px） */
        private double featherPx = 1.5;
        /** 环境反射色（暖中性） */
        private String ambientColor = "#E8DCC8";
        /** 环境反射强度 0–1 */
        private double ambientOpacity = 0.14;
        /** 只保留最大连通色块：去掉抠图后残留的独立冰块/碎屑，避免“碎块悬空” */
        private boolean keepLargestOnly = true;
        /** 其余连通块面积 ≥ 最大块的该比例时一并保留（0 表示只留最大块） */
        private double minComponentRatio = 0.10;
        /** alpha 下限：低于该值的半透明像素视为原图残留投影/白雾，直接清掉 */
        private double alphaFloor = 60;
        /** alpha 上限：高于该值视为真实主体边缘，保持不透明 */
        private double alphaCeil = 180;
        /** 去掉底边连通的亮白碎块（碎冰/白底反光），避免落点基准被拖到脚外 */
        private boolean trimBottomBright = true;
    }
}
