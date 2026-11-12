package com.fresh.service.image;

import com.fresh.common.BackgroundRemover;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 本地商品图编辑实现（默认 provider，零云依赖）。
 *
 * <p><b>抠主体</b>：优先调用本机 rembg（U2Net / BiRefNet 等 ONNX 模型，Python 进程隔离），
 * 不可用时回退 {@link BackgroundRemover} 的纯 JDK 经典算法。两条路径都输出透明底 PNG，
 * 调用方无感知。</p>
 * <p><b>换背景</b>：白底 / 纯色 / 模板场景 + 柔和落地阴影，纯 Java2D 合成。</p>
 * <p><b>修光色</b>：灰度世界自动白平衡 + 目标亮度 gamma + 轻对比 + 轻度去噪 + 反锐化掩模。</p>
 */
@Component("localImageEditProvider")
public class LocalImageEditProvider implements ImageEditProvider {

    private static final Logger log = LoggerFactory.getLogger(LocalImageEditProvider.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MAX_INPUT_BYTES = 12L * 1024 * 1024;
    /** 子进程脚本：走 rembg Python API，不依赖 rembg CLI（CLI 在 2.0.87 缺 filetype 依赖） */
    /** 常驻 worker：模型只加载一次，单张抠图从 ~5s 降到亚秒级 */
    private static final String REMBG_WORKER_SCRIPT = String.join("\n",
            "import sys, json, base64, io",
            "from rembg import remove, new_session",
            "from PIL import Image",
            "session = new_session(sys.argv[1])",
            "sys.stdout.write('READY\\n'); sys.stdout.flush()",
            "for line in sys.stdin:",
            "    line = line.strip()",
            "    if not line: continue",
            "    try:",
            "        im = Image.open(io.BytesIO(base64.b64decode(line))).convert('RGBA')",
            "        out = remove(im, session=session)",
            "        buf = io.BytesIO(); out.save(buf, 'PNG')",
            "        sys.stdout.write(json.dumps({'ok': True, 'img': base64.b64encode(buf.getvalue()).decode()})+'\\n')",
            "    except Exception as e:",
            "        sys.stdout.write(json.dumps({'ok': False, 'error': str(e)})+'\\n')",
            "    sys.stdout.flush()");

    @Value("${image.local.rembg.enabled:true}")
    private boolean rembgEnabled;
    @Value("${image.local.rembg.python:python}")
    private String python;
    @Value("${image.local.rembg.model:u2net}")
    private String rembgModel;
    @Value("${image.local.rembg.timeout-ms:120000}")
    private long rembgTimeoutMs;
    @Value("${image.local.rembg.check-timeout-ms:20000}")
    private long rembgCheckTimeoutMs;
    @Value("${image.local.template-path:}")
    private String templatePath;
    @Value("${image.local.template-dir:}")
    private String templateDir;
    @org.springframework.beans.factory.annotation.Autowired
    private ProductImageSettings settings;

    private final ThreadLocal<String> matteEngine = ThreadLocal.withInitial(() -> "classic");
    private final ThreadLocal<Map<String, Object>> lastCompositionMeta =
            ThreadLocal.withInitial(LinkedHashMap::new);
    private final Object workerLock = new Object();
    private final ExecutorService rembgReader = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "rembg-reader");
        t.setDaemon(true);
        return t;
    });
    private Process rembgWorker;
    private BufferedWriter workerIn;
    private BufferedReader workerOut;
    private volatile Boolean rembgAvailable;
    private volatile String rembgVersion = "";

    @Override
    public String id() {
        return "local";
    }

    @Override
    public boolean supports(Capability capability) {
        return true;
    }

    /** 本次抠图实际使用的引擎：rembg:u2net / classic */
    public String matteEngine() {
        return matteEngine.get();
    }

    /** 本次合成的预设与阴影参数（供接口返回与验收留档） */
    public Map<String, Object> lastCompositionMeta() {
        return new LinkedHashMap<>(lastCompositionMeta.get());
    }

    public boolean rembgAvailable() {
        return rembgEnabled && checkRembg();
    }

    public String rembgVersion() {
        checkRembg();
        return rembgVersion;
    }

    @Override
    public byte[] removeSubject(byte[] input) throws Exception {
        if (input == null || input.length == 0) {
            throw new IOException("图片内容为空");
        }
        if (input.length > MAX_INPUT_BYTES) {
            throw new IOException("图片超过 12MB，请压缩后再试");
        }
        if (rembgEnabled && checkRembg()) {
            try {
                byte[] out = runRembg(input);
                matteEngine.set("rembg:" + rembgModel);
                return out;
            } catch (Exception e) {
                log.warn("rembg 抠图失败，回退纯 JDK 算法: {}", e.getMessage());
            }
        }
        matteEngine.set("classic");
        return BackgroundRemover.removeBackground(input);
    }

    @Override
    public byte[] replaceBackground(byte[] subjectPng, BackgroundSpec spec) throws Exception {
        int w = spec == null || spec.width() <= 0 ? 2400 : spec.width();
        int h = spec == null || spec.height() <= 0 ? 1800 : spec.height();
        BufferedImage subject = ImageIO.read(new ByteArrayInputStream(subjectPng));
        if (subject == null) {
            throw new IOException("抠图结果无法解析");
        }
        BufferedImage canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            paintBackground(g, w, h, spec);
            paintSubjectWithShadow(g, subject, w, h, spec);
        } finally {
            g.dispose();
        }
        return encodePng(canvas);
    }

    @Override
    public byte[] correctLightColor(byte[] input) throws Exception {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(input));
        if (img == null) {
            throw new IOException("图片无法解析");
        }
        int w = img.getWidth();
        int h = img.getHeight();
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);

        // 灰度世界白平衡：只统计非背景像素（排除近白/近黑），避免白底把增益拉回 1
        double sr = 0, sg = 0, sb = 0, sl = 0;
        long n = 0;
        for (int p : px) {
            int r = (p >> 16) & 0xFF, gg = (p >> 8) & 0xFF, b = p & 0xFF;
            int mx = Math.max(r, Math.max(gg, b));
            int mn = Math.min(r, Math.min(gg, b));
            if (mx > 248 || mx < 12 || mx - mn < 6) {
                continue;
            }
            sr += r;
            sg += gg;
            sb += b;
            sl += 0.299 * r + 0.587 * gg + 0.114 * b;
            n++;
        }
        double gr = 1, gg2 = 1, gb = 1;
        double meanLuma = 170;
        if (n > 200) {
            double ar = sr / n, ag = sg / n, ab = sb / n;
            double gray = (ar + ag + ab) / 3.0;
            gr = clamp(gray / Math.max(1, ar), 0.90, 1.10);
            gg2 = clamp(gray / Math.max(1, ag), 0.90, 1.10);
            gb = clamp(gray / Math.max(1, ab), 0.90, 1.10);
            meanLuma = sl / n;
        }
        // 商品主体目标亮度：提亮但不把高光顶爆
        double target = 176;
        double gamma = Math.log(clamp(target / 255.0, 0.02, 0.98))
                / Math.log(clamp(meanLuma / 255.0, 0.02, 0.98));
        gamma = clamp(gamma, 0.78, 1.45);
        int[] lutR = buildLut(gr, gamma);
        int[] lutG = buildLut(gg2, gamma);
        int[] lutB = buildLut(gb, gamma);

        int[] corrected = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = lutR[(p >> 16) & 0xFF];
            int g0 = lutG[(p >> 8) & 0xFF];
            int b = lutB[p & 0xFF];
            // 轻微饱和度提升（围绕亮度，避免偏色）
            double y = 0.299 * r + 0.587 * g0 + 0.114 * b;
            r = clampInt(y + (r - y) * 1.06);
            g0 = clampInt(y + (g0 - y) * 1.06);
            b = clampInt(y + (b - y) * 1.06);
            corrected[i] = 0xFF000000 | (r << 16) | (g0 << 8) | b;
        }

        // 轻度去噪（3x3 均值 18% 混合）+ 反锐化掩模（35%），只作用于细节，不改构图
        int[] blurred = boxBlur(corrected, w, h);
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int base = corrected[i];
            int soft = blurred[i];
            int r = softChannel(base, soft, 0.18, 0.35, 16);
            int g0 = softChannel(base, soft, 0.18, 0.35, 8);
            int b = softChannel(base, soft, 0.18, 0.35, 0);
            out[i] = 0xFF000000 | (r << 16) | (g0 << 8) | b;
        }
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        dst.setRGB(0, 0, w, h, out, 0, w);
        return encodePng(dst);
    }

    // ------------------------------------------------------------------
    // 合成
    // ------------------------------------------------------------------

    private void paintBackground(Graphics2D g, int w, int h, BackgroundSpec spec) throws IOException {
        String mode = spec == null || spec.mode() == null ? "WHITE" : spec.mode().toUpperCase();
        switch (mode) {
            case "COLOR" -> {
                g.setColor(parseColor(spec.color(), Color.WHITE));
                g.fillRect(0, 0, w, h);
            }
            case "TEMPLATE", "SCENE" -> {
                BufferedImage tmpl = loadTemplate(spec);
                if (tmpl == null) {
                    // 验收要求暖中性底、无纯白、无渐变带：用 #E7F0E2 纯色兜底
                    g.setColor(parseColor(spec == null ? null : spec.color(), new Color(0xE7F0E2)));
                    g.fillRect(0, 0, w, h);
                } else {
                    drawCover(g, tmpl, w, h);
                }
            }
            default -> {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, w, h);
            }
        }
    }

    private BufferedImage loadTemplate(BackgroundSpec spec) {
        if (spec != null && StringUtils.hasText(templateDir) && StringUtils.hasText(spec.templateKey())) {
            String key = spec.templateKey().replaceAll("[^A-Za-z0-9_-]", "");
            for (String prefix : new String[]{"plate-", "plate_"}) {
                for (String ext : new String[]{".jpg", ".jpeg", ".png", ".webp"}) {
                    BufferedImage img = readQuietly(Path.of(templateDir.trim(), prefix + key + ext));
                    if (img != null) {
                        return img;
                    }
                }
            }
        }
        return readQuietly(StringUtils.hasText(templatePath) ? Path.of(templatePath.trim()) : null);
    }

    private BufferedImage readQuietly(Path path) {
        if (path == null) {
            return null;
        }
        try {
            BufferedImage img = ImageIO.read(path.toFile());
            if (img == null) {
                log.warn("场景模板无法解析: {}", path);
            }
            return img;
        } catch (Exception e) {
            log.warn("场景模板读取失败 {}: {}", path, e.getMessage());
            return null;
        }
    }

    private void drawCover(Graphics2D g, BufferedImage img, int w, int h) {
        double scale = Math.max((double) w / img.getWidth(), (double) h / img.getHeight());
        int dw = (int) Math.round(img.getWidth() * scale);
        int dh = (int) Math.round(img.getHeight() * scale);
        g.drawImage(img, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
    }

    private void paintSubjectWithShadow(Graphics2D g, BufferedImage subject, int canvasW, int canvasH,
                                        BackgroundSpec spec) {
        boolean white = spec != null && "WHITE".equalsIgnoreCase(spec.mode());
        String presetKey = white ? "white"
                : (spec == null || spec.templateKey() == null ? "default" : spec.templateKey());
        ProductImageSettings.Preset preset = settings.presetFor(presetKey);
        // 去掉原图残留的半透明投影/白雾：否则换到深色台面会变成一圈灰雾，是“拼图感”的头号来源
        subject = remapAlpha(subject, preset.getAlphaFloor(), preset.getAlphaCeil());
        // 去掉主体底部残留的冰块/白底反光：它们会把包围盒底边拖到主体脚下之外，落点一算就“飘”
        if (preset.isTrimBottomBright()) {
            subject = trimBottomBright(subject);
        }
        if (preset.isKeepLargestOnly()) {
            subject = keepLargestComponent(subject, preset.getMinComponentRatio());
        }
        int[] bounds = alphaBounds(subject);
        if (bounds == null) {
            return; // 全透明：没有主体，保留背景
        }
        int sx = bounds[0], sy = bounds[1], sw = bounds[2], sh = bounds[3];

        BufferedImage prepared = featherAndTint(subject, sx, sy, sw, sh, preset);

        // 落点：底边压在预设的底板平面，顶部留安全区；禁止悬空居中
        double bottomY = canvasH * clamp(preset.getSurfaceY(), 0.55, 0.94);
        double topMargin = canvasH * 0.08;
        double maxHeight = Math.min(bottomY - topMargin, canvasH * clamp(preset.getSubjectHeightScale(), 0.2, 0.95));
        double scale = Math.min(canvasW * preset.getSubjectWidthScale() / sw, maxHeight / sh);
        scale = Math.max(0.01, scale);
        int dw = Math.max(1, (int) Math.round(sw * scale));
        int dh = Math.max(1, (int) Math.round(sh * scale));
        int dx = (canvasW - dw) / 2;
        int dy = (int) Math.round(bottomY) - dh;

        // 合成参数留痕：验收时以这条日志为准（运行时实际值，不是配置文件抄写）
        log.info("画面合成 preset={} canvas={}x{} surfaceY={} subjectBottom={}px "
                        + "contact[thickness={},blur={},opacity={}] "
                        + "cast[offsetX={},offsetY={},blur={},opacity={},height={}] "
                        + "feather={}px ambient={}@{} perspectiveGain={}",
                presetKey, canvasW, canvasH, preset.getSurfaceY(), dy + dh,
                preset.getContactHeight(), preset.getContactBlur(), preset.getContactOpacity(),
                preset.getCastOffsetX(), preset.getCastOffsetY(), preset.getCastBlur(),
                preset.getCastOpacity(), preset.getCastHeight(),
                preset.getFeatherPx(), preset.getAmbientColor(), preset.getAmbientOpacity(),
                preset.getPerspectiveBottomGain());

        // 1) 大范围投影：按每列实际底边向右下铺开，低透明度、软边（左上主光的反方向）
        drawFootprintShadow(g, prepared, dx, dy, dw, dh,
                preset.getCastHeight(), preset.getCastOpacity(), preset.getCastBlur(),
                (int) Math.round(canvasW * preset.getCastOffsetX()),
                (int) Math.round(canvasH * preset.getCastOffsetY()));
        // 2) 接触阴影：同一套底边轮廓，厚度小、浓度高、半径小，负责“贴住台面”
        drawFootprintShadow(g, prepared, dx, dy, dw, dh,
                preset.getContactHeight(), preset.getContactOpacity(), preset.getContactBlur(),
                0, Math.max(1, (int) Math.round(dh * 0.004)));
        // 3) 主体：轻微梯形透视 + 羽化/环境色边缘
        drawTapered(g, prepared, 0, 0, sw, sh, dx, dy, dw, dh, preset.getPerspectiveBottomGain());

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("preset", presetKey);
        meta.put("canvas", canvasW + "x" + canvasH);
        meta.put("surfaceY", preset.getSurfaceY());
        meta.put("subjectBottomPx", dy + dh);
        meta.put("subjectWidthScale", preset.getSubjectWidthScale());
        meta.put("subjectHeightScale", preset.getSubjectHeightScale());
        meta.put("perspectiveBottomGain", preset.getPerspectiveBottomGain());
        meta.put("castOffsetX", preset.getCastOffsetX());
        meta.put("castOffsetY", preset.getCastOffsetY());
        meta.put("castBlur", preset.getCastBlur());
        meta.put("castOpacity", preset.getCastOpacity());
        meta.put("castHeight", preset.getCastHeight());
        meta.put("contactHeight", preset.getContactHeight());
        meta.put("contactBlur", preset.getContactBlur());
        meta.put("contactOpacity", preset.getContactOpacity());
        meta.put("featherPx", preset.getFeatherPx());
        meta.put("ambientColor", preset.getAmbientColor());
        meta.put("ambientOpacity", preset.getAmbientOpacity());
        meta.put("keepLargestOnly", preset.isKeepLargestOnly());
        lastCompositionMeta.set(meta);
    }

    /**
     * alpha 重映射：低于 floor 的半透明像素直接归零，高于 ceil 的保持不透明，
     * 中间做 smoothstep。抠图会把原图自带的柔和投影/白雾留成 30–180 的 alpha，
     * 换背景后就是一圈灰雾；这一步只处理 alpha，不动主体颜色。
     */
    private static BufferedImage remapAlpha(BufferedImage src, double floor, double ceil) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = src.getRGB(0, 0, w, h, null, 0, w);
        double lo = clamp(floor, 0, 250);
        double hi = Math.max(lo + 1, clamp(ceil, 1, 255));
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int a = px[i] >>> 24;
            double t = clamp((a - lo) / (hi - lo), 0, 1);
            t = t * t * (3 - 2 * t);
            out[i] = (clampInt(t * 255) << 24) | (px[i] & 0x00FFFFFF);
        }
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        dst.setRGB(0, 0, w, h, out, 0, w);
        return dst;
    }

    /**
     * 去掉主体底部边缘的亮白连通块（原图里的碎冰、白底反光）。
     *
     * <p>这类碎片常与主体相接，抠图后会把包围盒底边拖到主体脚下以外；
     * 用包围盒底边当落点基准时，主体就会悬在投影上方。只删“从底边连通进去的亮白块”，
     * 蟹壳高光位于中部、不与底边连通，不会被误删。</p>
     */
    private static BufferedImage trimBottomBright(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] bounds = alphaBounds(src);
        if (bounds == null) {
            return src;
        }
        int[] px = src.getRGB(0, 0, w, h, null, 0, w);
        boolean[] bright = new boolean[px.length];
        for (int i = 0; i < px.length; i++) {
            if ((px[i] >>> 24) < 160) {
                continue;
            }
            int r = (px[i] >> 16) & 0xFF;
            int g = (px[i] >> 8) & 0xFF;
            int b = px[i] & 0xFF;
            int mx = Math.max(r, Math.max(g, b));
            int mn = Math.min(r, Math.min(g, b));
            bright[i] = mx >= 168 && mx - mn <= 48;
        }
        boolean[] kill = new boolean[px.length];
        int[] stack = new int[px.length];
        int sp = 0;
        int from = Math.max(0, bounds[1] + bounds[3] - Math.max(24, bounds[3] * 3 / 10));
        int to = Math.min(h, bounds[1] + bounds[3]);
        for (int y = from; y < to; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (bright[i] && !kill[i]) {
                    kill[i] = true;
                    stack[sp++] = i;
                }
            }
        }
        while (sp > 0) {
            int p = stack[--sp];
            int x = p % w;
            int y = p / w;
            if (x > 0 && bright[p - 1] && !kill[p - 1]) {
                kill[p - 1] = true;
                stack[sp++] = p - 1;
            }
            if (x + 1 < w && bright[p + 1] && !kill[p + 1]) {
                kill[p + 1] = true;
                stack[sp++] = p + 1;
            }
            if (y > 0 && bright[p - w] && !kill[p - w]) {
                kill[p - w] = true;
                stack[sp++] = p - w;
            }
            if (y + 1 < h && bright[p + w] && !kill[p + w]) {
                kill[p + w] = true;
                stack[sp++] = p + w;
            }
        }
        int count = 0;
        for (boolean k : kill) {
            if (k) {
                count++;
            }
        }
        if (count < 200) {
            return src;
        }
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            out[i] = kill[i] ? (px[i] & 0x00FFFFFF) : px[i];
        }
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        dst.setRGB(0, 0, w, h, out, 0, w);
        return dst;
    }

    /**
     * 只保留最大连通块（面积 ≥ 最大块 × ratio 的块一并保留）。
     * 抠图常把原图里独立的冰块、碎屑一起留下，这些碎块换个背景就会“悬空”，
     * 是合成图一眼看出是拼的典型破绽。
     */
    private static BufferedImage keepLargestComponent(BufferedImage src, double ratio) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = src.getRGB(0, 0, w, h, null, 0, w);
        boolean[] solid = new boolean[px.length];
        for (int i = 0; i < px.length; i++) {
            solid[i] = (px[i] >>> 24) > 24;
        }
        int[] label = new int[px.length];
        int[] stack = new int[px.length];
        int[] areas = new int[Math.max(1, px.length / 64)];
        int labelCount = 0;
        int best = 0;
        for (int i = 0; i < solid.length; i++) {
            if (!solid[i] || label[i] != 0) {
                continue;
            }
            if (labelCount >= areas.length) {
                break;
            }
            int id = labelCount + 1;
            int sp = 0;
            stack[sp++] = i;
            label[i] = id;
            int area = 0;
            while (sp > 0) {
                int p = stack[--sp];
                area++;
                int x = p % w;
                int y = p / w;
                if (x > 0 && solid[p - 1] && label[p - 1] == 0) {
                    label[p - 1] = id;
                    stack[sp++] = p - 1;
                }
                if (x + 1 < w && solid[p + 1] && label[p + 1] == 0) {
                    label[p + 1] = id;
                    stack[sp++] = p + 1;
                }
                if (y > 0 && solid[p - w] && label[p - w] == 0) {
                    label[p - w] = id;
                    stack[sp++] = p - w;
                }
                if (y + 1 < h && solid[p + w] && label[p + w] == 0) {
                    label[p + w] = id;
                    stack[sp++] = p + w;
                }
            }
            areas[labelCount] = area;
            if (area > areas[best]) {
                best = labelCount;
            }
            labelCount++;
        }
        if (labelCount <= 1) {
            return src;
        }
        int threshold = (int) Math.round(areas[best] * clamp(ratio, 0, 1));
        boolean[] keep = new boolean[labelCount + 1];
        boolean any = false;
        for (int i = 0; i < labelCount; i++) {
            if (areas[i] >= threshold) {
                keep[i + 1] = true;
                any = true;
            }
        }
        if (!any) {
            return src;
        }
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int a = px[i] >>> 24;
            boolean kept = a <= 24 || keep[label[i]];
            out[i] = kept ? px[i] : (a == 0 ? 0 : (px[i] & 0x00FFFFFF));
        }
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        dst.setRGB(0, 0, w, h, out, 0, w);
        return dst;
    }

    /** 羽化 1–2px + 边缘极淡环境反射色，避免“贴纸边” */
    private BufferedImage featherAndTint(BufferedImage subject, int sx, int sy, int sw, int sh,
                                         ProductImageSettings.Preset preset) {
        BufferedImage work = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_ARGB);
        int[] px = subject.getRGB(sx, sy, sw, sh, null, 0, sw);
        int[] alpha = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            alpha[i] = px[i] >>> 24;
        }
        int passes = Math.max(1, (int) Math.round(preset.getFeatherPx()));
        for (int i = 0; i < passes; i++) {
            alpha = blurAlpha(alpha, sw, sh);
        }
        int[] eroded = minAlpha3x3(alpha, sw, sh);
        Color ambient = parseColor(preset.getAmbientColor(), new Color(0xE8DCC8));
        double strength = clamp(preset.getAmbientOpacity(), 0, 0.5);
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int a = alpha[i];
            int edge = Math.max(0, a - eroded[i]);
            double blend = edge / 255.0 * strength;
            int r = (px[i] >> 16) & 0xFF;
            int gg = (px[i] >> 8) & 0xFF;
            int b = px[i] & 0xFF;
            r = clampInt(r * (1 - blend) + ambient.getRed() * blend);
            gg = clampInt(gg * (1 - blend) + ambient.getGreen() * blend);
            b = clampInt(b * (1 - blend) + ambient.getBlue() * blend);
            out[i] = (a << 24) | (r << 16) | (gg << 8) | b;
        }
        work.setRGB(0, 0, sw, sh, out, 0, sw);
        return work;
    }

    /**
     * 脚印式阴影：按主体每一列的真实底边向下铺开，再模糊。
     *
     * <p>普通做法是把整块剪影压扁后平移到右下，问题是主体底部高低不平时，
     * 高处的脚没有影子、影子又堆在最低点，画面里就是“悬空 + 影子分离”。
     * 这里逐列取底边（脚在哪就在哪投影），接触阴影和大范围投影共用同一套轮廓，
     * 只是厚度、浓度、模糊、位移不同。</p>
     */
    private void drawFootprintShadow(Graphics2D g, BufferedImage subject, int dx, int dy, int dw, int dh,
                                     double thicknessRatio, double opacity, double blurPx,
                                     int shiftX, int shiftY) {
        int sw = subject.getWidth();
        int sh = subject.getHeight();
        int mw = Math.max(8, dw / 4);
        int mh = Math.max(8, dh / 4);
        int[] src = subject.getRGB(0, 0, sw, sh, null, 0, sw);
        int[] bottom = new int[mw];
        java.util.Arrays.fill(bottom, -1);
        for (int x = 0; x < mw; x++) {
            int sxp = Math.min(sw - 1, (int) ((long) x * sw / mw));
            for (int y = mh - 1; y >= 0; y--) {
                int syp = Math.min(sh - 1, (int) ((long) y * sh / mh));
                if ((src[syp * sw + sxp] >>> 24) > 128) {
                    bottom[x] = y;
                    break;
                }
            }
        }
        int thick = Math.max(2, (int) Math.round(mh * clamp(thicknessRatio, 0.01, 1.0)));
        int[] px = new int[mw * mh];
        for (int x = 0; x < mw; x++) {
            if (bottom[x] < 0) {
                continue;
            }
            for (int k = 0; k <= thick; k++) {
                int y = bottom[x] + k;
                if (y < 0 || y >= mh) {
                    continue;
                }
                double fade = 1.0 - 0.85 * (k / (double) thick);
                px[y * mw + x] = (int) Math.round(255 * clamp(opacity * fade, 0, 0.95)) << 24;
            }
        }
        BufferedImage mask = new BufferedImage(mw, mh, BufferedImage.TYPE_INT_ARGB);
        mask.setRGB(0, 0, mw, mh, px, 0, mw);
        BufferedImage blurred = blurArgb(mask, Math.max(1, (int) Math.round(blurPx / 4.0)));
        g.drawImage(blurred, dx + shiftX, dy + shiftY, dw, dh, null);
    }

    /** 主体底部轻微放大（梯形透视），避免完全平贴的纸片感 */
    private void drawTapered(Graphics2D g, BufferedImage img, int sx, int sy, int sw, int sh,
                             int dx, int dy, int dw, int dh, double bottomGain) {
        double gain = clamp(bottomGain, 1.0, 1.10);
        if (gain <= 1.001 || dh < 4) {
            g.drawImage(img, dx, dy, dx + dw, dy + dh, sx, sy, sx + sw, sy + sh, null);
            return;
        }
        int bands = Math.min(dh, 480);
        for (int i = 0; i < bands; i++) {
            int y0 = dy + i * dh / bands;
            int y1 = dy + (i + 1) * dh / bands;
            double t = (i + 0.5) / bands;
            int lineW = (int) Math.round(dw * (1 + (gain - 1) * t));
            int lineX = dx - (lineW - dw) / 2;
            int srcY0 = sy + i * sh / bands;
            int srcY1 = sy + (i + 1) * sh / bands;
            g.drawImage(img, lineX, y0, lineX + lineW, y1, sx, srcY0, sx + sw, srcY1, null);
        }
    }

    private static int[] minAlpha3x3(int[] alpha, int w, int h) {
        int[] out = new int[alpha.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int min = 255;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        int v = alpha[yy * w + xx];
                        if (v < min) min = v;
                    }
                }
                out[y * w + x] = min;
            }
        }
        return out;
    }

    private static BufferedImage blurArgb(BufferedImage src, int passes) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = src.getRGB(0, 0, w, h, null, 0, w);
        for (int p = 0; p < passes; p++) {
            int[] next = new int[px.length];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int a = 0, r = 0, g0 = 0, b = 0, n = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        int yy = y + dy;
                        if (yy < 0 || yy >= h) continue;
                        for (int dx = -1; dx <= 1; dx++) {
                            int xx = x + dx;
                            if (xx < 0 || xx >= w) continue;
                            int v = px[yy * w + xx];
                            a += v >>> 24;
                            r += (v >> 16) & 0xFF;
                            g0 += (v >> 8) & 0xFF;
                            b += v & 0xFF;
                            n++;
                        }
                    }
                    next[y * w + x] = ((a / n) << 24) | ((r / n) << 16) | ((g0 / n) << 8) | (b / n);
                }
            }
            px = next;
        }
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, w, h, px, 0, w);
        return out;
    }

    private static int[] alphaBounds(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((img.getRGB(x, y) >>> 24) > 8) {
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return null;
        }
        return new int[]{minX, minY, maxX - minX + 1, maxY - minY + 1};
    }

    // ------------------------------------------------------------------
    // rembg 子进程
    // ------------------------------------------------------------------

    private boolean checkRembg() {
        Boolean cached = rembgAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (rembgAvailable != null) {
                return rembgAvailable;
            }
            try {
                Process p = new ProcessBuilder(python, "-c", "import rembg; print(rembg.__version__)")
                        .redirectErrorStream(true).start();
                boolean done = p.waitFor(rembgCheckTimeoutMs, TimeUnit.MILLISECONDS);
                if (!done) {
                    p.destroyForcibly();
                    rembgAvailable = false;
                } else if (p.exitValue() == 0) {
                    rembgVersion = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                    rembgAvailable = true;
                    log.info("本地抠图模型可用: rembg {}（python={}, model={}）", rembgVersion, python, rembgModel);
                } else {
                    rembgAvailable = false;
                }
            } catch (Exception e) {
                rembgAvailable = false;
                log.info("未检测到 rembg（{}），抠图使用纯 JDK 算法", e.getMessage());
            }
            return rembgAvailable;
        }
    }

    /** 常驻 worker 处理；进程异常时重启并重试一次，仍失败由上层回退经典算法 */
    private byte[] runRembg(byte[] input) throws Exception {
        synchronized (workerLock) {
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    ensureWorker();
                    String payload = Base64.getEncoder().encodeToString(input);
                    workerIn.write(payload);
                    workerIn.newLine();
                    workerIn.flush();

                    Future<String> future = rembgReader.submit(workerOut::readLine);
                    String line;
                    try {
                        line = future.get(rembgTimeoutMs, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException e) {
                        future.cancel(true);
                        destroyWorker();
                        throw new IOException("rembg 处理超时（" + rembgTimeoutMs + "ms）");
                    }
                    if (line == null) {
                        destroyWorker();
                        throw new IOException("rembg worker 无响应");
                    }
                    JsonNode node = MAPPER.readTree(line);
                    if (!node.path("ok").asBoolean()) {
                        throw new IOException("rembg 处理失败: " + node.path("error").asText(""));
                    }
                    return Base64.getDecoder().decode(node.path("img").asText(""));
                } catch (IOException e) {
                    last = e;
                    destroyWorker();
                    if (attempt == 1) {
                        throw e;
                    }
                    log.warn("rembg worker 异常，重启后重试: {}", e.getMessage());
                }
            }
            throw last == null ? new IOException("rembg 处理失败") : last;
        }
    }

    private void ensureWorker() throws Exception {
        if (rembgWorker != null && rembgWorker.isAlive()) {
            return;
        }
        destroyWorker();
        Process p = new ProcessBuilder(python, "-u", "-c", REMBG_WORKER_SCRIPT, rembgModel)
                .redirectErrorStream(false)
                .start();
        BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter in = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        // 丢弃 stderr，避免 Python 日志/进度条写满管道阻塞 worker
        rembgReader.submit(() -> {
            try (InputStream err = p.getErrorStream()) {
                err.transferTo(OutputStream.nullOutputStream());
            } catch (IOException ignored) {
                // worker 退出时管道关闭属正常
            }
        });
        Future<String> ready = rembgReader.submit(out::readLine);
        String line;
        try {
            line = ready.get(rembgTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            ready.cancel(true);
            p.destroyForcibly();
            throw new IOException("rembg worker 启动超时（模型首次下载可能较慢）");
        }
        if (!"READY".equals(line)) {
            p.destroyForcibly();
            throw new IOException("rembg worker 启动失败: " + line);
        }
        rembgWorker = p;
        workerIn = in;
        workerOut = out;
        log.info("rembg 常驻 worker 已就绪（model={}）", rembgModel);
    }

    private void destroyWorker() {
        try {
            if (workerIn != null) {
                workerIn.close();
            }
        } catch (IOException ignored) {
            // 管道已断
        }
        try {
            if (workerOut != null) {
                workerOut.close();
            }
        } catch (IOException ignored) {
            // 管道已断
        }
        if (rembgWorker != null && rembgWorker.isAlive()) {
            rembgWorker.destroyForcibly();
        }
        rembgWorker = null;
        workerIn = null;
        workerOut = null;
    }

    @PreDestroy
    public void shutdown() {
        synchronized (workerLock) {
            destroyWorker();
        }
        rembgReader.shutdownNow();
    }

    // ------------------------------------------------------------------
    // 像素工具
    // ------------------------------------------------------------------

    private static int[] buildLut(double gain, double gamma) {
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            double v = clamp(i / 255.0 * gain, 0, 1);
            v = Math.pow(v, gamma);
            double c = (v - 0.5) * 1.06 + 0.5; // 轻对比
            lut[i] = clampInt(c * 255);
        }
        return lut;
    }

    private static int[] boxBlur(int[] px, int w, int h) {
        int[] out = new int[px.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        int p = px[yy * w + xx];
                        r += (p >> 16) & 0xFF;
                        g += (p >> 8) & 0xFF;
                        b += p & 0xFF;
                        n++;
                    }
                }
                out[y * w + x] = 0xFF000000 | ((r / n) << 16) | ((g / n) << 8) | (b / n);
            }
        }
        return out;
    }

    /** 3x3 均值模糊，输入输出都是 0–255 的 alpha 值（不是已移位的 ARGB int） */
    private static int[] blurAlpha(int[] px, int w, int h) {
        int[] out = new int[px.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        sum += px[yy * w + xx];
                        n++;
                    }
                }
                out[y * w + x] = sum / n;
            }
        }
        return out;
    }

    /** 去噪混合 + 反锐化：base 与 blur 按 denoise 混合后再叠加 sharpen×(base-blur) */
    private static int softChannel(int base, int blur, double denoise, double sharpen, int shift) {
        int b = (base >> shift) & 0xFF;
        int s = (blur >> shift) & 0xFF;
        double soft = b * (1 - denoise) + s * denoise;
        double sharp = soft + sharpen * (b - s);
        return clampInt(sharp);
    }

    private static Color parseColor(String value, Color fallback) {
        if (!StringUtils.hasText(value)) {
            return fallback;
        }
        try {
            return Color.decode(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static byte[] encodePng(BufferedImage img) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (!ImageIO.write(img, "png", bos)) {
            throw new IOException("PNG 编码失败");
        }
        return bos.toByteArray();
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampInt(double v) {
        return (int) Math.max(0, Math.min(255, Math.round(v)));
    }
}
