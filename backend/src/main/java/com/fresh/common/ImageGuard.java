package com.fresh.common;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Dimension;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * 图片安全校验：在真正解码像素前，只读文件头拿到宽高。
 *
 * <p>ImageIO.read 会按 IHDR/SOF 声明的尺寸一次性分配整张位图，几 KB 的压缩炸弹
 * 可瞬间放大成几百 MB 甚至 GB，造成堆内存耗尽。因此所有会解码图片的上传入口
 * 都必须先经过本类校验，再调用 ImageIO.read。</p>
 */
public final class ImageGuard {

    /** 与前端上传要求、镜像站保持一致的最大边长 */
    public static final int MAX_SIDE = 3000;
    /** 最大像素数：3000 x 3000，防止「长边压线、另一边超长」绕开边长限制 */
    public static final long MAX_PIXELS = 9_000_000L;

    private ImageGuard() {
    }

    /**
     * 只读图片头，返回真实宽高；无法识别（如 WebP 无内置解码器）时返回 null。
     */
    public static Dimension dimensions(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                return width > 0 && height > 0 ? new Dimension(width, height) : null;
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * 头校验：无法识别、边长超限或总像素超限都抛 IOException。
     * 校验通过后再解码，内存占用上限约 36MB（3000 x 3000 x 4B）。
     */
    public static Dimension requireWithinLimit(byte[] bytes) throws IOException {
        Dimension size = dimensions(bytes);
        if (size == null) {
            throw new IOException("无法识别图片内容");
        }
        if (size.width > MAX_SIDE || size.height > MAX_SIDE
                || (long) size.width * size.height > MAX_PIXELS) {
            throw new IOException("图片尺寸过大（" + size.width + "x" + size.height
                    + "），请压缩至 " + MAX_SIDE + "px 以内");
        }
        return size;
    }
}
