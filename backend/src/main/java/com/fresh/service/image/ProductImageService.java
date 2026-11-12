package com.fresh.service.image;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fresh.common.BizException;
import com.fresh.entity.Category;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import lombok.Data;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 商品图一键修图服务（商家视角）。
 *
 * <p>主链路：实拍图 → 抠主体 → 换背景/场景 → 修光色 → 多比例多尺寸交付。
 * Provider 可替换：默认 local（rembg/U2Net 可选 + 纯 JDK 兜底），
 * 云端实现按 {@code image.provider} 配置加载；任何云端步骤失败自动回退本地，
 * 不阻塞商家出图。</p>
 *
 * <p>输出按《商品图验收目标清单》：4:3 2400×1800、3:2 1800×1200、1:1 1600×1600，
 * 主体占画面 55–65%，四周留白 8–12%；另出 1200w / 600w 及 WebP/AVIF（可用时）。</p>
 */
@Service
public class ProductImageService {

    private static final Logger log = LoggerFactory.getLogger(ProductImageService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String IMAGE_WEBP_SCRIPT = String.join("\n",
            "import sys, json",
            "from PIL import Image",
            "jobs = json.load(open(sys.argv[1], encoding='utf-8'))",
            "for j in jobs:",
            "    im = Image.open(j['src']).convert('RGB')",
            "    if j['format'] == 'webp':",
            "        im.save(j['dst'], 'WEBP', quality=82, method=6)",
            "    else:",
            "        im.save(j['dst'], 'AVIF', quality=55)");

    @Autowired
    private List<ImageEditProvider> providers;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private CategoryMapper categoryMapper;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;
    @Value("${image.provider:local}")
    private String providerId;
    @Value("${image.output.ratios:4x3:2400x1800,3x2:1800x1200,1x1:1600x1600}")
    private String ratiosConfig;
    @Value("${image.output.widths:1200,600}")
    private String widthsConfig;
    @Value("${image.local.modern-formats:true}")
    private boolean modernFormats;
    @Value("${image.local.modern-formats-python:python}")
    private String modernFormatsPython;
    @Value("${image.local.modern-formats-timeout-ms:120000}")
    private long modernFormatsTimeoutMs;

    /**
     * 一键修图：传图或商品 id，返回多尺寸结果；同一商品重复调用会覆盖数据库指向，
     * 旧版本文件与原图不删除。
     */
    public ImgResult enhance(Long userId, String role, Long productId, byte[] input,
                             String backgroundMode, String color, String categoryHint) {
        long start = System.currentTimeMillis();
        Product product = productId == null ? null : requireOwned(productId, userId, role);
        byte[] src = input;
        if (src == null || src.length == 0) {
            if (product == null) {
                throw new BizException("请上传实拍图，或指定已有商品 id");
            }
            src = readProductImage(product);
        }
        if (src.length > 12L * 1024 * 1024) {
            throw new BizException("图片超过 12MB，请压缩后再试");
        }
        String ext = sniffExt(src);
        String version = newVersion();
        String base = "ai" + (productId == null ? "tmp" : productId) + "_" + version;
        Path dir = productDir();
        ImgResult result = new ImgResult();
        result.setProductId(productId);
        result.setVersion(version);
        result.getWarnings();

        try {
            String originalUrl = save(dir, base + "_src" + ext, src);
            result.setOriginalUrl(originalUrl);

            ImageEditProvider local = local();
            ImageEditProvider primary = primary();

            // 1) 抠主体：声明支持才用云端，异常/不支持一律回退本地
            ImageEditProvider matteProvider = pick(primary, local, ImageEditProvider.Capability.REMOVE_SUBJECT);
            long stageStart = System.currentTimeMillis();
            byte[] cutout;
            try {
                cutout = matteProvider.removeSubject(src);
            } catch (Exception e) {
                if (matteProvider != local) {
                    result.getWarnings().add("云端抠图失败，已回退本地：" + e.getMessage());
                    matteProvider = local;
                    cutout = local.removeSubject(src);
                } else {
                    throw e;
                }
            }
            result.getStageMs().put("matte", System.currentTimeMillis() - stageStart);
            stageStart = System.currentTimeMillis();
            result.getStages().put("matte", stageName(matteProvider, local));
            result.setCutoutUrl(save(dir, base + "_cutout.png", cutout));

            // 2) 换背景 / 合成场景
            String sceneKey = product != null ? sceneKey(product) : sceneKeyByText(categoryHint);
            ImageEditProvider.BackgroundSpec spec = new ImageEditProvider.BackgroundSpec(
                    normalizeMode(backgroundMode), colorOrDefault(color),
                    2400, 1800, sceneKey);
            ImageEditProvider bgProvider = pick(primary, local, ImageEditProvider.Capability.REPLACE_BACKGROUND);
            byte[] composed;
            try {
                composed = bgProvider.replaceBackground(cutout, spec);
            } catch (Exception e) {
                if (bgProvider != local) {
                    result.getWarnings().add("云端换背景失败，已回退本地合成：" + e.getMessage());
                    bgProvider = local;
                    composed = local.replaceBackground(cutout, spec);
                } else {
                    throw e;
                }
            }
            result.getStageMs().put("background", System.currentTimeMillis() - stageStart);
            stageStart = System.currentTimeMillis();
            result.getStages().put("background", stageName(bgProvider, local));
            Map<String, Object> compMeta = bgProvider.lastCompositionMeta();
            if (!compMeta.isEmpty()) {
                result.setPreset(String.valueOf(compMeta.getOrDefault("preset", "")));
                result.setShadowParams(compMeta);
            }

            // 3) 修光色
            ImageEditProvider colorProvider = pick(primary, local, ImageEditProvider.Capability.CORRECT_LIGHT_COLOR);
            byte[] corrected;
            try {
                corrected = colorProvider.correctLightColor(composed);
            } catch (Exception e) {
                if (colorProvider != local) {
                    result.getWarnings().add("云端修光色失败，已回退本地校正：" + e.getMessage());
                    colorProvider = local;
                    corrected = local.correctLightColor(composed);
                } else {
                    throw e;
                }
            }
            result.getStageMs().put("color", System.currentTimeMillis() - stageStart);
            result.getStages().put("color", stageName(colorProvider, local));

            BufferedImage master = readImage(corrected);
            if (master == null) {
                throw new IOException("修图结果无法解析");
            }
            VariantSet set = writeVariants(master, base, dir, result.getWarnings());
            result.setVariants(set.variants);
            result.setMainImage(set.mainImage);
            result.setImages(set.images);
            result.setProvider(primary.id());
            result.setMock(false);
            result.setFallback(result.getWarnings().size() > 0);

            if (product != null) {
                updateProductImages(product.getId(), set.mainImage, set.images);
            }
            result.setElapsedMs(System.currentTimeMillis() - start);
            result.setMessage(result.isFallback()
                    ? "已出图（部分步骤回退本地，详见 warnings）" : "已出图");
            return result;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("商品图修图失败 productId={} provider={}", productId, providerId, e);
            throw new BizException("修图失败：" + e.getMessage());
        }
    }

    /**
     * 文生图降级路径：仅商品没有任何实拍图时使用。
     */
    public ImgResult generate(Long userId, String role, Long productId, String name,
                              String category, String sellingPoints) {
        long start = System.currentTimeMillis();
        Product product = requireOwned(productId, userId, role);
        if (StringUtils.hasText(product.getMainImage())) {
            throw new BizException("该商品已有实拍图，请使用「一键修图」，不要用文生图替代实物");
        }
        String version = newVersion();
        String base = "ai" + productId + "_" + version;
        Path dir = productDir();
        ImgResult result = new ImgResult();
        result.setProductId(productId);
        result.setVersion(version);
        result.getWarnings();

        String prompt = "生鲜电商商品场景图：" + safe(name, product.getName())
                + "，类目：" + safe(category, "生鲜")
                + (StringUtils.hasText(sellingPoints) ? "，卖点：" + sellingPoints : "")
                + "，真实摄影，原木/亚麻暖中性场景，侧上方柔光，柔和落地阴影，主体占画面约60%，"
                + "白平衡5200-5600K，构图居中，4:3，高清质感，不添加文字和水印";
        String negative = "低质量,模糊,变形,畸形,多余手指,文字,价签,水印,过曝,塑料感,AI涂抹";

        ImageEditProvider primary = primary();
        byte[] generated = null;
        boolean mock = false;
        String usedProvider = primary.id();
        if (primary.supports(ImageEditProvider.Capability.TEXT_TO_IMAGE) && primary.available()) {
            try {
                generated = primary.generateFromText(prompt, negative, "1440*1080");
            } catch (Exception e) {
                result.getWarnings().add("云端文生图失败，返回占位图：" + e.getMessage());
            }
        } else {
            result.getWarnings().add("未配置可用的文生图 Provider，返回占位图");
        }
        if (generated == null) {
            generated = placeholder(product.getName(), 2400, 1800);
            mock = true;
            usedProvider = "placeholder";
        }
        try {
            String originalUrl = save(dir, base + "_gen_src.png", generated);
            result.setOriginalUrl(originalUrl);
            result.setCutoutUrl(null);
            result.getStages().put("generate", usedProvider);

            BufferedImage master = readImage(generated);
            if (master == null) {
                throw new IOException("生成结果无法解析");
            }
            VariantSet set = writeVariants(master, base, dir, result.getWarnings());
            result.setVariants(set.variants);
            result.setMainImage(set.mainImage);
            result.setImages(set.images);
            result.setProvider(usedProvider);
            result.setMock(mock);
            result.setFallback(!result.getWarnings().isEmpty());
            updateProductImages(product.getId(), set.mainImage, set.images);
            result.setElapsedMs(System.currentTimeMillis() - start);
            result.setMessage(mock ? "未配置图像模型，已返回占位图（mock）" : "已生成辅助商品图");
            return result;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("生成商品图失败：" + e.getMessage());
        }
    }

    /** 当前 Provider 状态（供商家端/运维排查） */
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("defaultProvider", providerId);
        List<Map<String, Object>> list = new ArrayList<>();
        for (ImageEditProvider p : providers) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.id());
            item.put("available", p.available());
            List<String> caps = new ArrayList<>();
            for (ImageEditProvider.Capability c : ImageEditProvider.Capability.values()) {
                if (p.supports(c)) {
                    caps.add(c.name());
                }
            }
            item.put("capabilities", caps);
            if (p instanceof LocalImageEditProvider local) {
                item.put("rembgAvailable", local.rembgAvailable());
                item.put("rembgVersion", local.rembgVersion());
            }
            list.add(item);
        }
        out.put("providers", list);
        out.put("ratios", ratiosConfig);
        out.put("widths", widthsConfig);
        return out;
    }

    // ------------------------------------------------------------------
    // Provider 选择
    // ------------------------------------------------------------------

    private ImageEditProvider primary() {
        ImageEditProvider fallback = local();
        for (ImageEditProvider p : providers) {
            if (p.id().equalsIgnoreCase(providerId)) {
                return p.available() ? p : fallback;
            }
        }
        return fallback;
    }

    private ImageEditProvider local() {
        for (ImageEditProvider p : providers) {
            if ("local".equals(p.id())) {
                return p;
            }
        }
        throw new IllegalStateException("本地图像 Provider 未注册");
    }

    private ImageEditProvider pick(ImageEditProvider primary, ImageEditProvider local,
                                   ImageEditProvider.Capability capability) {
        return primary.available() && primary.supports(capability) ? primary : local;
    }

    private static String stageName(ImageEditProvider used, ImageEditProvider local) {
        if (used == local) {
            return "local";
        }
        return used.id();
    }

    // ------------------------------------------------------------------
    // 多比例/多尺寸输出
    // ------------------------------------------------------------------

    private VariantSet writeVariants(BufferedImage master, String base, Path dir, List<String> warnings)
            throws IOException {
        VariantSet set = new VariantSet();
        Map<String, int[]> ratios = parseRatios();
        int[] widths = parseWidths();
        List<Map<String, String>> modernJobs = new ArrayList<>();
        List<Path> jpegs = new ArrayList<>();

        for (Map.Entry<String, int[]> e : ratios.entrySet()) {
            String ratioKey = e.getKey();
            int rw = e.getValue()[0];
            int rh = e.getValue()[1];
            BufferedImage cropped = centerCrop(master, rw, rh);
            Map<String, String> urls = new LinkedHashMap<>();
            // 每个比例都出「原尺寸 + 1200 + 600」：验收要求 4:3 2400×1800 必须存在
            List<Integer> ratioWidths = new ArrayList<>();
            ratioWidths.add(rw);
            for (int w : widths) {
                if (w < rw && !ratioWidths.contains(w)) {
                    ratioWidths.add(w);
                }
            }
            for (int width : ratioWidths) {
                int height = (int) Math.round((double) rh * width / rw);
                BufferedImage sized = resize(cropped, width, height);
                long cap = width <= 600 ? 150 * 1024L : (width <= 1200 ? 350 * 1024L : 900 * 1024L);
                String name = base + "_" + ratioKey + "_" + width;
                Path jpg = dir.resolve(name + ".jpg");
                writeJpegWithLimit(sized, jpg, cap);
                jpegs.add(jpg);
                urls.put(String.valueOf(width), "/products/" + name + ".jpg");
                if (modernFormats) {
                    modernJobs.add(job(jpg, dir.resolve(name + ".webp"), "webp"));
                    modernJobs.add(job(jpg, dir.resolve(name + ".avif"), "avif"));
                }
            }
            set.variants.put(ratioKey, urls);
        }

        // 首图：4:3 1200w；图集：各比例 1200w + 600w（保持前端 cover 裁切安全）
        Map<String, String> first = set.variants.getOrDefault("4x3", set.variants.values().iterator().next());
        set.mainImage = first.getOrDefault("1200", first.values().iterator().next());
        StringBuilder gallery = new StringBuilder();
        for (String ratio : new String[]{"4x3", "3x2", "1x1"}) {
            Map<String, String> m = set.variants.get(ratio);
            if (m == null) {
                continue;
            }
            for (String w : new String[]{"1200", "600"}) {
                String u = m.get(w);
                if (StringUtils.hasText(u)) {
                    if (gallery.length() > 0) {
                        gallery.append(',');
                    }
                    gallery.append(u);
                }
            }
        }
        set.images = gallery.toString();

        if (modernFormats && !modernJobs.isEmpty()) {
            encodeModern(modernJobs, warnings);
            for (Map.Entry<String, Map<String, String>> e : set.variants.entrySet()) {
                Map<String, String> urls = e.getValue();
                List<String> jpgUrls = new ArrayList<>(urls.values());
                for (String jpgUrl : jpgUrls) {
                    int w = parseWidthFromUrl(jpgUrl);
                    urls.put(w + "_webp", jpgUrl.replace(".jpg", ".webp"));
                    urls.put(w + "_avif", jpgUrl.replace(".jpg", ".avif"));
                }
            }
        }
        return set;
    }

    private static Map<String, String> job(Path src, Path dst, String format) {
        Map<String, String> j = new LinkedHashMap<>();
        j.put("src", src.toString());
        j.put("dst", dst.toString());
        j.put("format", format);
        return j;
    }

    /** 一次 Python 进程批量转 WebP/AVIF；失败只降级为仅 JPEG，不影响主流程 */
    private void encodeModern(List<Map<String, String>> jobs, List<String> warnings) {
        Path manifest = null;
        try {
            manifest = Files.createTempFile("fresh-img-", ".json");
            Files.writeString(manifest, MAPPER.writeValueAsString(jobs), StandardCharsets.UTF_8);
            Process p = new ProcessBuilder(modernFormatsPython, "-c", IMAGE_WEBP_SCRIPT, manifest.toString())
                    .redirectErrorStream(true).start();
            boolean done = p.waitFor(modernFormatsTimeoutMs, TimeUnit.MILLISECONDS);
            String console = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!done) {
                p.destroyForcibly();
                warnings.add("WebP/AVIF 转码超时，已保留 JPEG");
            } else if (p.exitValue() != 0) {
                warnings.add("WebP/AVIF 转码失败，已保留 JPEG：" + tail(console, 200));
                log.warn("WebP/AVIF 转码失败: {}", tail(console, 800));
            }
        } catch (Exception e) {
            warnings.add("WebP/AVIF 转码不可用，已保留 JPEG：" + e.getMessage());
        } finally {
            if (manifest != null) {
                try {
                    Files.deleteIfExists(manifest);
                } catch (IOException ignored) {
                    // 临时清单清理失败无影响
                }
            }
        }
    }

    private Map<String, int[]> parseRatios() {
        Map<String, int[]> out = new LinkedHashMap<>();
        for (String part : ratiosConfig.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length != 2) {
                continue;
            }
            String[] wh = kv[1].toLowerCase(Locale.ROOT).split("x");
            if (wh.length != 2) {
                continue;
            }
            try {
                out.put(kv[0].trim(), new int[]{Integer.parseInt(wh[0]), Integer.parseInt(wh[1])});
            } catch (NumberFormatException ignored) {
                // 配置项非法则忽略
            }
        }
        if (out.isEmpty()) {
            out.put("4x3", new int[]{2400, 1800});
        }
        return out;
    }

    private int[] parseWidths() {
        List<Integer> list = new ArrayList<>();
        for (String s : widthsConfig.split(",")) {
            try {
                int w = Integer.parseInt(s.trim());
                if (w > 0) {
                    list.add(w);
                }
            } catch (NumberFormatException ignored) {
                // 忽略非法宽度
            }
        }
        if (list.isEmpty()) {
            list.add(1200);
            list.add(600);
        }
        list.sort((a, b) -> b - a);
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static BufferedImage centerCrop(BufferedImage src, int tw, int th) {
        double srcRatio = (double) src.getWidth() / src.getHeight();
        double dstRatio = (double) tw / th;
        BufferedImage cropped;
        if (Math.abs(srcRatio - dstRatio) < 1e-6) {
            cropped = src;
        } else if (srcRatio > dstRatio) {
            int cw = (int) Math.round(src.getHeight() * dstRatio);
            int x = (src.getWidth() - cw) / 2;
            cropped = src.getSubimage(x, 0, cw, src.getHeight());
        } else {
            int ch = (int) Math.round(src.getWidth() / dstRatio);
            int y = (src.getHeight() - ch) / 2;
            cropped = src.getSubimage(0, y, src.getWidth(), ch);
        }
        return resize(cropped, tw, th);
    }

    private static BufferedImage resize(BufferedImage src, int w, int h) {
        if (src.getWidth() == w && src.getHeight() == h) {
            return src;
        }
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    private static void writeJpegWithLimit(BufferedImage img, Path target, long maxBytes) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + Thread.currentThread().getId());
        // 逐级降质直到满足体积上限；细腻场景（如 1:1 1200）在 0.5 仍可能超 350KB
        float[] qualities = {0.94f, 0.90f, 0.84f, 0.78f, 0.70f, 0.62f, 0.55f, 0.48f, 0.42f, 0.36f};
        try {
            for (float q : qualities) {
                // 必须每轮删除旧 tmp：ImageOutputStream 不截断文件，降质后的短内容会让
                // 文件长度停留在上一轮（体积上限永远判定失败，且文件尾部残留脏数据）
                Files.deleteIfExists(tmp);
                ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(q);
                try (ImageOutputStream ios = ImageIO.createImageOutputStream(tmp.toFile())) {
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(img, null, null), param);
                } finally {
                    writer.dispose();
                }
                if (Files.size(tmp) <= maxBytes) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    return;
                }
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    // ------------------------------------------------------------------
    // 存储 / 商品写入
    // ------------------------------------------------------------------

    private Path productDir() {
        Path dir = Paths.get(uploadDir, "products").toAbsolutePath().normalize();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BizException("图片存储目录不可用：" + e.getMessage());
        }
        return dir;
    }

    private static String save(Path dir, String filename, byte[] bytes) throws IOException {
        Path target = dir.resolve(filename).normalize();
        if (!target.startsWith(dir)) {
            throw new IOException("非法文件名");
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + Thread.currentThread().getId());
        try {
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return "/products/" + filename;
    }

    private void updateProductImages(Long productId, String mainImage, String images) {
        productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, productId)
                .set(Product::getMainImage, mainImage)
                .set(Product::getImages, images)
                .set(Product::getUpdatedAt, LocalDateTime.now()));
    }

    private Product requireOwned(Long productId, Long userId, String role) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            throw new BizException("商品不存在");
        }
        if ("ADMIN".equals(role)) {
            return p;
        }
        Merchant m = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null || !"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("当前账号未关联已审核商家店铺");
        }
        if (!Objects.equals(p.getMerchantId(), m.getId())) {
            throw new BizException("无权操作该商品");
        }
        return p;
    }

    private byte[] readProductImage(Product product) {
        String url = product.getMainImage();
        if (!StringUtils.hasText(url)) {
            throw new BizException("该商品还没有实拍图，请先上传，或使用文生图辅助路径");
        }
        if (!url.startsWith("/products/")) {
            throw new BizException("仅支持本地 /products/ 商品图，外链图片请先上传");
        }
        String filename = url.substring("/products/".length());
        if (filename.contains("/") || filename.contains("..")) {
            throw new BizException("商品图地址非法");
        }
        Path path = Paths.get(uploadDir, "products", filename).toAbsolutePath().normalize();
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new BizException("商品原图不存在或无法读取");
        }
    }

    // ------------------------------------------------------------------
    // 杂项
    // ------------------------------------------------------------------

    private String sceneKey(Product product) {
        String categoryName = "";
        if (product.getCategoryId() != null) {
            Category c = categoryMapper.selectById(product.getCategoryId());
            if (c != null) {
                categoryName = c.getName();
            }
        }
        return sceneKeyByText(categoryName + " " + safe(product.getName(), ""));
    }

    private static String sceneKeyByText(String text) {
        String t = text == null ? "" : text;
        String lower = t.toLowerCase(Locale.ROOT);
        if (lower.contains("seafood") || lower.contains("fish") || lower.contains("shrimp")) {
            return "seafood";
        }
        if (lower.contains("meat") || lower.contains("beef") || lower.contains("pork")) {
            return "meat";
        }
        if (lower.contains("dairy") || lower.contains("milk") || lower.contains("egg")) {
            return "dairy";
        }
        if (lower.contains("noodle") || lower.contains("dumpling")) {
            return "noodle";
        }
        if (lower.contains("produce") || lower.contains("fruit") || lower.contains("veg")) {
            return "produce";
        }
        if (t.matches(".*(肉|禽|鸡|鸭|牛|羊|猪).*")) {
            return "meat";
        }
        if (t.matches(".*(水产|海鲜|鱼|虾|蟹|贝).*")) {
            return "seafood";
        }
        if (t.matches(".*(蛋|奶|乳|豆制品).*")) {
            return "dairy";
        }
        if (t.matches(".*(面|饺|包|点|粉).*")) {
            return "noodle";
        }
        return "produce";
    }

    private static String normalizeMode(String mode) {
        if (!StringUtils.hasText(mode)) {
            return "SCENE";
        }
        String m = mode.trim().toUpperCase(Locale.ROOT);
        return switch (m) {
            case "WHITE", "COLOR", "TEMPLATE", "SCENE" -> m;
            default -> "SCENE";
        };
    }

    private static String colorOrDefault(String color) {
        return StringUtils.hasText(color) ? color.trim() : "#E7F0E2";
    }

    private static String sniffExt(byte[] b) {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return ".png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return ".jpg";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return ".webp";
        }
        throw new BizException("仅支持 JPG / PNG / WebP 图片");
    }

    private static BufferedImage readImage(byte[] bytes) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    private static byte[] placeholder(String name, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0xE7F0E2));
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(0x9DB39A));
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setFont(new Font("Microsoft YaHei", Font.BOLD, 96));
        String title = safe(name, "商品图");
        g.drawString(title, Math.max(80, (w - g.getFontMetrics().stringWidth(title)) / 2), h / 2 - 20);
        g.setFont(new Font("Microsoft YaHei", Font.PLAIN, 52));
        String tip = "AI 占位图（未配置图像模型）";
        g.drawString(tip, Math.max(80, (w - g.getFontMetrics().stringWidth(tip)) / 2), h / 2 + 100);
        g.dispose();
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            return bos.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static int parseWidthFromUrl(String url) {
        String name = url.substring(url.lastIndexOf('/') + 1);
        String[] parts = name.split("_");
        for (int i = parts.length - 1; i >= 0; i--) {
            String p = parts[i].replaceAll("[^0-9].*$", "");
            try {
                return Integer.parseInt(p);
            } catch (NumberFormatException ignored) {
                // 继续向前找
            }
        }
        return 0;
    }

    private static String tail(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    private static String safe(String value, String fallback) {
        return StringUtils.hasText(value) ? value : fallback;
    }

    /** 版本号毫秒 + 4 位随机，避免并发修同一商品时文件名互相覆盖 */
    private static String newVersion() {
        return System.currentTimeMillis()
                + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
    }

    private static class VariantSet {
        Map<String, Map<String, String>> variants = new LinkedHashMap<>();
        String mainImage;
        String images;
    }

    @Data
    public static class ImgResult {
        private Long productId;
        private String version;
        /** 主 Provider（用于元数据；分阶段实际使用见 stages） */
        private String provider;
        /** true 表示返回的是占位图，未真实生成 */
        private boolean mock;
        /** 是否有步骤回退本地 */
        private boolean fallback;
        private long elapsedMs;
        /** matte / background / color / generate → 实际 provider */
        private final Map<String, String> stages = new LinkedHashMap<>();
        /** 各阶段耗时（毫秒）：matte / background / color，与 stages 同键 */
        private final Map<String, Long> stageMs = new LinkedHashMap<>();
        private String originalUrl;
        private String cutoutUrl;
        /** 本次合成使用的场景预设名（seafood / default / white） */
        private String preset;
        /** 接地感参数留档：落点、投影偏移/模糊/不透明度、接触阴影、羽化、环境色 */
        private Map<String, Object> shadowParams = new LinkedHashMap<>();
        /** ratio → width → url */
        private Map<String, Map<String, String>> variants = new LinkedHashMap<>();
        private String mainImage;
        private String images;
        private final List<String> warnings = new ArrayList<>();
        private String message;
    }
}
