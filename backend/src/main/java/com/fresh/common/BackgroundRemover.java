package com.fresh.common;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 商品图背景去除（经典算法，零外部依赖）。
 *
 * <p>与项目内其它能力保持一致的做法：{@code MinimalSmtpClient} 自实现 SMTP 子集、
 * {@code MinimalMqttClient} 自实现 MQTT 3.1.1——都不引第三方 SDK，保证任何离线
 * 环境一键构建通过。本类同理：只用 JDK 自带的 {@code javax.imageio} / {@code java.awt}，
 * 不接分割模型、不调用外部服务，把 {@code RemoveBgController} 的接口契约落成真实可用
 * 的实现。</p>
 *
 * <p><b>算法流程</b>（适合商品摄影常见的相对纯净背景：纯色 / 浅色 / 渐变）：</p>
 * <ol>
 *   <li><b>背景建模</b>：采样图片四边一圈像素，K-Means（K=4，确定性初始化）聚出背景色簇
 *       （均值色心），可同时表达纯色与多色 / 渐变背景；</li>
 *   <li><b>容差估计</b>：取各簇内平均色散的最大值乘系数，夹在 [10, 60]——既抗 JPEG 噪点，
 *       又不至于把与背景接近的前景误判进去；</li>
 *   <li><b>软阈值 alpha</b>：逐像素算到最近色心的 RGB 距离，落在 [容差, 2.5×容差] 软带内
 *       的给中间透明度，之外非 0 即 255，边缘过渡自然；</li>
 *   <li><b>去噪与补洞</b>：3x3 多数表决清掉孤立斑点；再从四边泛洪标记「真正与外界相连的
 *       背景」，够不到的背景判成前景——商品表面的高光点 / 水滴因此不会被误抠掉；</li>
 *   <li><b>边缘羽化</b>：对二值掩膜做两轮 3x3 均值模糊得到半透明 fringe，输出 PNG。</li>
 * </ol>
 *
 * <p><b>适用边界</b>（如实说明，不夸大）：背景与前景颜色必须有可区分性；复杂实景背景
 * （纹理、多主体交叠）效果有限，此类场景应替换为深度学习分割模型——届时只需改
 * {@link #removeBackground(BufferedImage)} 内部实现，接口与调用方不变。</p>
 */
public final class BackgroundRemover {

    private BackgroundRemover() {
    }

    /** 背景色簇数：兼顾纯色与「双色 / 渐变」背景，簇过多会把前景边缘也建模进去 */
    private static final int K = 4;
    /** K-Means 迭代上限（收敛即提前退出） */
    private static final int KMEANS_ITERS = 12;
    /** 边界采样点数上限（按步长抽样，大图不超采） */
    private static final int MAX_BORDER_SAMPLES = 24000;
    /** 容差下限：抗 JPEG 白底的压缩噪点 */
    private static final double TOL_FLOOR = 10;
    /** 容差上限：防止色散大的背景把前景一起判成背景 */
    private static final double TOL_CEIL = 60;
    /** 容差 = 最大簇内平均色散 × 该系数 */
    private static final double TOL_FACTOR = 2.2;
    /** 软阈值带上限 = 容差 × 该系数，带内线性过渡 */
    private static final double SOFT_WIDTH = 2.5;
    /** 边长小于该值的图不做处理（算法无意义，且边界采样会失真） */
    private static final int MIN_SIDE = 16;
    /** 输入像素 alpha 低于该值视为已透明，直接保留 */
    private static final int ALPHA_TRANSPARENT = 32;
    /** 解码后像素上限（4096×4096，RGBA 约 64MB）：与镜像 removebg.MAX_PIXELS 同口径，挡住解压炸弹 */
    private static final int MAX_PIXELS = 4096 * 4096;

    /**
     * 入口：输入原始图片字节，返回去除背景后的透明底 PNG 字节。
     *
     * @param input JPG / PNG 字节（WebP 标准 ImageIO 不解码，会抛 IOException）
     * @return 透明底 PNG 字节
     * @throws IOException 无法解码或 PNG 编码失败
     */
    public static byte[] removeBackground(byte[] input) throws IOException {
        checkDimensions(input);
        BufferedImage src = ImageIO.read(new ByteArrayInputStream(input));
        if (src == null) {
            throw new IOException("无法解析图片内容（格式不支持或文件损坏）");
        }
        BufferedImage out = removeBackground(src);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (!ImageIO.write(out, "png", bos)) {
            throw new IOException("PNG 编码失败");
        }
        return bos.toByteArray();
    }

    /**
     * 解码前只读文件头拿尺寸，超限直接拒绝：高压缩比的小文件可解压成数 GB 像素，
     * 先建解码器再判断就晚了。无法识别的格式不在此拦截，交给 ImageIO.read 统一报错。
     */
    private static void checkDimensions(byte[] input) throws IOException {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(input))) {
            if (iis == null) {
                return;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels > MAX_PIXELS) {
                    throw new IOException("图片尺寸过大（超过 4096×4096），请压缩后再试");
                }
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * 核心：返回带透明通道的结果图（{@link BufferedImage#TYPE_INT_ARGB}）。
     * 输入图不被修改；尺寸与前景颜色保持原样。
     */
    public static BufferedImage removeBackground(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();

        if (w < MIN_SIDE || h < MIN_SIDE) {
            return img; // 太小：边界采样无统计意义，原样转 PNG
        }

        int[] px = img.getRGB(0, 0, w, h, null, 0, w);

        // 1) 背景色模型：边界采样 + K-Means
        int[] border = sampleBorder(px, w, h);
        double[][] centroids = kMeans(border, K, KMEANS_ITERS);
        double tol = tolerance(border, centroids);
        double tolLo = tol;
        double tolHi = tol * SOFT_WIDTH;
        double invBand = 255.0 / (tolHi - tolLo);

        // 2) 逐像素软阈值 alpha（已透明像素保留透明）
        byte[] alpha = new byte[w * h];
        for (int i = 0; i < px.length; i++) {
            if ((px[i] >>> 24) < ALPHA_TRANSPARENT) {
                alpha[i] = 0;
                continue;
            }
            int r = (px[i] >> 16) & 0xFF, gg = (px[i] >> 8) & 0xFF, b = px[i] & 0xFF;
            double d2min = Double.MAX_VALUE;
            for (double[] cen : centroids) {
                double dr = r - cen[0], dg = gg - cen[1], db = b - cen[2];
                double d2 = dr * dr + dg * dg + db * db;
                if (d2 < d2min) {
                    d2min = d2;
                }
                if (d2min <= tolLo * tolLo) {
                    break; // 已判背景，其余色心不用再看（绝大多数像素走此捷径）
                }
            }
            double d = Math.sqrt(d2min);
            int a;
            if (d <= tolLo) {
                a = 0;
            } else if (d >= tolHi) {
                a = 255;
            } else {
                a = (int) Math.round((d - tolLo) * invBand);
            }
            alpha[i] = (byte) a;
        }

        // 3) 3x3 多数表决：清孤立前景斑点（JPEG 噪点）与孤立背景斑点
        byte[] fg = majorityVote(alpha, w, h);

        // 4) 泛洪补洞：从四边出发够不到的背景 → 前景（保住商品上的高光 / 水滴）
        fillHoles(fg, w, h);

        // 5) 两轮 3x3 模糊：先把 0/1 掩膜摊成 0..255 alpha，再平滑一次，边缘得到半透明 fringe
        byte[] feather = smoothAlpha(maskToAlpha(fg, w, h), w, h);
        for (int i = 0; i < px.length; i++) {
            int a = feather[i] & 0xFF;
            px[i] = (a << 24) | (px[i] & 0x00FFFFFF);
        }
        img.setRGB(0, 0, w, h, px, 0, w);
        return img;
    }

    /** 采样四边一圈像素（按步长抽样），跳过已透明像素。 */
    private static int[] sampleBorder(int[] px, int w, int h) {
        List<Integer> out = new ArrayList<>();
        int step = Math.max(1, (int) Math.ceil((2.0 * (w + h)) / MAX_BORDER_SAMPLES));
        for (int x = 0; x < w; x += step) {
            addOpaque(out, px[x]);
            addOpaque(out, px[(h - 1) * w + x]);
        }
        for (int y = 0; y < h; y += step) {
            addOpaque(out, px[y * w]);
            addOpaque(out, px[y * w + w - 1]);
        }
        if (out.isEmpty()) { // 理论上到不了：四边全透明
            out.add(0xFFFFFFFF);
        }
        int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = out.get(i);
        }
        return arr;
    }

    private static void addOpaque(List<Integer> out, int argb) {
        if ((argb >>> 24) >= ALPHA_TRANSPARENT) {
            out.add(argb);
        }
    }

    /**
     * K-Means（确定性初始化：等步长取样本做初始色心，无随机数，结果可复现）。
     * 空簇保持原色心不动，避免把有效色心拖没。
     */
    private static double[][] kMeans(int[] samples, int k, int iters) {
        double[][] cent = new double[k][3];
        int stride = Math.max(1, samples.length / k);
        for (int j = 0; j < k; j++) {
            int c = samples[Math.min(samples.length - 1, j * stride)];
            cent[j][0] = (c >> 16) & 0xFF;
            cent[j][1] = (c >> 8) & 0xFF;
            cent[j][2] = c & 0xFF;
        }
        int[] assign = new int[samples.length];
        for (int it = 0; it < iters; it++) {
            boolean changed = false;
            for (int i = 0; i < samples.length; i++) {
                int best = nearest(samples[i], cent);
                if (assign[i] != best) {
                    assign[i] = best;
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
            double[] sr = new double[k], sg = new double[k], sb = new double[k];
            int[] cnt = new int[k];
            for (int i = 0; i < samples.length; i++) {
                int j = assign[i], c = samples[i];
                sr[j] += (c >> 16) & 0xFF;
                sg[j] += (c >> 8) & 0xFF;
                sb[j] += c & 0xFF;
                cnt[j]++;
            }
            for (int j = 0; j < k; j++) {
                if (cnt[j] > 0) {
                    cent[j][0] = sr[j] / cnt[j];
                    cent[j][1] = sg[j] / cnt[j];
                    cent[j][2] = sb[j] / cnt[j];
                }
            }
        }
        return cent;
    }

    private static int nearest(int argb, double[][] cent) {
        double r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int j = 0; j < cent.length; j++) {
            double dr = r - cent[j][0], dg = g - cent[j][1], db = b - cent[j][2];
            double d = dr * dr + dg * dg + db * db;
            if (d < bd) {
                bd = d;
                best = j;
            }
        }
        return best;
    }

    /** 容差 = 最大簇内平均色散 × 系数，夹在 [TOL_FLOOR, TOL_CEIL]。 */
    private static double tolerance(int[] samples, double[][] cent) {
        double[] sum = new double[cent.length];
        int[] cnt = new int[cent.length];
        for (int c : samples) {
            int j = nearest(c, cent);
            double dr = ((c >> 16) & 0xFF) - cent[j][0];
            double dg = ((c >> 8) & 0xFF) - cent[j][1];
            double db = (c & 0xFF) - cent[j][2];
            sum[j] += Math.sqrt(dr * dr + dg * dg + db * db);
            cnt[j]++;
        }
        double maxMean = 0;
        for (int j = 0; j < cent.length; j++) {
            if (cnt[j] > 0) {
                maxMean = Math.max(maxMean, sum[j] / cnt[j]);
            }
        }
        return Math.min(TOL_CEIL, Math.max(TOL_FLOOR, maxMean * TOL_FACTOR));
    }

    /** 3x3 多数表决：≥5 票前景、≤3 票背景、4 票平局保持原值。返回 0/1 掩膜。
     *  注意 byte 有符号：必须先 &amp; 0xFF 再与 128 比较，直接写 alpha[i] &gt;= 128 恒为 false。 */
    private static byte[] majorityVote(byte[] alpha, int w, int h) {
        byte[] bin = new byte[w * h];
        for (int i = 0; i < alpha.length; i++) {
            bin[i] = ((alpha[i] & 0xFF) >= 128) ? (byte) 1 : (byte) 0;
        }
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x, cnt = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        cnt += bin[i + dy * w + dx];
                    }
                }
                if (cnt >= 5) {
                    bin[i] = 1;
                } else if (cnt <= 3) {
                    bin[i] = 0;
                }
            }
        }
        return bin;
    }

    /**
     * 泛洪补洞：从四边对所有背景像素做 DFS，够不到的背景判成前景。
     * 显式 int 栈（不用 ArrayDeque&lt;Integer&gt;，避免 9M 像素级装箱）。
     */
    private static void fillHoles(byte[] bin, int w, int h) {
        boolean[] reached = new boolean[w * h];
        int[] stack = new int[w * h];
        int sp = 0;
        for (int x = 0; x < w; x++) {
            sp = seed(stack, sp, reached, bin, x);
            sp = seed(stack, sp, reached, bin, (h - 1) * w + x);
        }
        for (int y = 0; y < h; y++) {
            sp = seed(stack, sp, reached, bin, y * w);
            sp = seed(stack, sp, reached, bin, y * w + w - 1);
        }
        while (sp > 0) {
            int i = stack[--sp];
            int x = i % w, y = i / w;
            if (x > 0) {
                sp = seed(stack, sp, reached, bin, i - 1);
            }
            if (x < w - 1) {
                sp = seed(stack, sp, reached, bin, i + 1);
            }
            if (y > 0) {
                sp = seed(stack, sp, reached, bin, i - w);
            }
            if (y < h - 1) {
                sp = seed(stack, sp, reached, bin, i + w);
            }
        }
        for (int i = 0; i < bin.length; i++) {
            if (bin[i] == 0 && !reached[i]) {
                bin[i] = 1; // 与外界不连通的背景 → 商品内部结构（水滴 / 高光 / 缝隙）
            }
        }
    }

    /**
     * 入栈即标记：若像原来那样出栈才标记，全背景图（无主体）会被四个邻居重复压栈，
     * 栈容量 w*h 必然溢出（ArrayIndexOutOfBounds），纯色图上传即 500。
     */
    private static int seed(int[] stack, int sp, boolean[] reached, byte[] bin, int i) {
        if (!reached[i] && bin[i] == 0) {
            reached[i] = true;
            stack[sp++] = i;
        }
        return sp;
    }

    /** 把 0/1 掩膜摊成 0..255 的 alpha 图：3x3 均值 ×255，内部保持 255，边缘产生过渡带。 */
    private static byte[] maskToAlpha(byte[] bin, int w, int h) {
        byte[] out = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) {
                        continue;
                    }
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) {
                            continue;
                        }
                        sum += bin[yy * w + xx];
                        n++;
                    }
                }
                out[y * w + x] = (byte) Math.round(sum * 255.0 / n);
            }
        }
        return out;
    }

    /** 平滑 alpha 图（0..255 → 0..255）：3x3 均值，不再乘系数（否则二次放大溢出）。 */
    private static byte[] smoothAlpha(byte[] alpha, int w, int h) {
        byte[] out = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) {
                        continue;
                    }
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) {
                            continue;
                        }
                        sum += alpha[yy * w + xx] & 0xFF;
                        n++;
                    }
                }
                out[y * w + x] = (byte) Math.round((double) sum / n);
            }
        }
        return out;
    }
}
