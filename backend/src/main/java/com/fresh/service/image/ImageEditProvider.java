package com.fresh.service.image;

/**
 * 商品图编辑能力抽象：抠主体 / 换背景 / 修光色，三类能力各一个方法。
 *
 * <p>实现可替换：默认 {@link LocalImageEditProvider}（本地零云依赖），云端实现按
 * {@code image.provider} 配置选择，未配置不加载。调用方只依赖本接口，不感知厂商。</p>
 */
public interface ImageEditProvider {

    /** 提供方标识，用于结果元数据（local / dashscope / ...） */
    String id();

    /** 是否声明支持某类能力；不支持的调用方应回退本地实现 */
    boolean supports(Capability capability);

    /** 提供方当前是否可用（云实现缺 Key 时为 false，调用方回退本地） */
    default boolean available() {
        return true;
    }

    /** 抠主体：输入原图字节（JPG/PNG/WebP），返回透明底 PNG 字节 */
    byte[] removeSubject(byte[] input) throws Exception;

    /** 换背景 + 合成：输入透明底主体 PNG，返回合成后的图片字节 */
    byte[] replaceBackground(byte[] subjectPng, BackgroundSpec spec) throws Exception;

    /** 修光色：提亮 / 白平衡 / 去偏色 / 轻度去噪与锐化 */
    byte[] correctLightColor(byte[] input) throws Exception;

    /** 文生图（辅助路径，仅商品无实拍图时使用）；默认不支持 */
    default byte[] generateFromText(String prompt, String negativePrompt, String size) throws Exception {
        throw new UnsupportedOperationException(id() + " 不支持文生图");
    }

    default boolean supportsTextToImage() {
        return supports(Capability.TEXT_TO_IMAGE);
    }

    /** 本次合成的预设/阴影参数（云端实现可为空；本地实现返回实际参数） */
    default java.util.Map<String, Object> lastCompositionMeta() {
        return java.util.Map.of();
    }

    enum Capability {
        REMOVE_SUBJECT,
        REPLACE_BACKGROUND,
        CORRECT_LIGHT_COLOR,
        TEXT_TO_IMAGE
    }

    /**
     * 背景参数。
     *
     * @param mode        WHITE / COLOR / TEMPLATE / SCENE
     * @param color       纯色背景色（#RRGGBB），mode=COLOR 时生效
     * @param width       输出画布宽（像素）
     * @param height      输出画布高（像素）
     * @param templateKey 场景模板键（produce/meat/seafood/dairy/noodle），mode=SCENE 时有意义
     */
    record BackgroundSpec(String mode, String color, int width, int height, String templateKey) {
        public static BackgroundSpec white(int width, int height) {
            return new BackgroundSpec("WHITE", "#FFFFFF", width, height, null);
        }

        public static BackgroundSpec scene(int width, int height, String templateKey) {
            return new BackgroundSpec("SCENE", "#E7F0E2", width, height, templateKey);
        }
    }
}
