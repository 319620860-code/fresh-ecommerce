package com.fresh.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BackgroundRemover 单元测试：全部用程序构造的确定性图片（无 JPEG 噪声、无随机数），
 * 对算法的每个环节给出可证伪的断言——背景透明、前景不透明、颜色保持、补洞、去斑点、
 * 边缘羽化、输出格式与异常路径。
 */
class BackgroundRemoverTest {

    // ---------- 辅助 ----------

    private static BufferedImage canvas(int w, int h) {
        return new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    }

    private static void fill(BufferedImage img, int argb) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                img.setRGB(x, y, argb);
            }
        }
    }

    private static void rect(BufferedImage img, int x0, int y0, int w, int h, int argb) {
        for (int y = y0; y < y0 + h; y++) {
            for (int x = x0; x < x0 + w; x++) {
                img.setRGB(x, y, argb);
            }
        }
    }

    private static int alphaAt(BufferedImage img, int x, int y) {
        return img.getRGB(x, y) >>> 24;
    }

    private static int rgbAt(BufferedImage img, int x, int y) {
        return img.getRGB(x, y) & 0x00FFFFFF;
    }

    // ---------- 用例 ----------

    @Test
    @DisplayName("纯色背景 + 中心物体：四角全透明、中心全不透明且颜色保持")
    void solidBackground_centerSquare_transparentCornersOpaqueCenter() {
        BufferedImage src = canvas(100, 100);
        fill(src, 0xFFC81E1E); // 红底
        rect(src, 30, 30, 40, 40, 0xFF1EC81E); // 绿块

        BufferedImage out = BackgroundRemover.removeBackground(src);

        assertEquals(0, alphaAt(out, 2, 2), "背景四角应全透明");
        assertEquals(0, alphaAt(out, 97, 2));
        assertEquals(0, alphaAt(out, 2, 97));
        assertEquals(255, alphaAt(out, 50, 50), "前景中心应全不透明");
        assertEquals(0x1EC81E, rgbAt(out, 50, 50), "前景颜色应保持原值");
        assertTrue(out.getColorModel().hasAlpha(), "输出必须带 alpha 通道");
    }

    @Test
    @DisplayName("白底商品图：边框全透明，主体全不透明（对应真实商品图场景）")
    void whiteBackground_transparentBorder() {
        BufferedImage src = canvas(80, 60);
        fill(src, 0xFFFFFFFF); // 白底
        // 画一个蓝色圆盘（粗略：距离圆心 <18 即主体）
        for (int y = 0; y < 60; y++) {
            for (int x = 0; x < 80; x++) {
                double d = Math.hypot(x - 40, y - 30);
                if (d < 18) {
                    src.setRGB(x, y, 0xFF1E50C8);
                }
            }
        }

        BufferedImage out = BackgroundRemover.removeBackground(src);

        assertEquals(0, alphaAt(out, 0, 0), "白底四角应全透明");
        assertEquals(0, alphaAt(out, 79, 0));
        assertEquals(0, alphaAt(out, 0, 59));
        assertEquals(0, alphaAt(out, 79, 59));
        assertEquals(255, alphaAt(out, 40, 30), "商品主体应全不透明");
    }

    @Test
    @DisplayName("渐变背景：边缘产生半透明过渡带（羽化生效）")
    void gradientBackground_producesSoftEdges() {
        BufferedImage src = canvas(100, 100);
        for (int x = 0; x < 100; x++) { // 黑 → 白水平渐变
            int v = x * 255 / 99;
            for (int y = 0; y < 100; y++) {
                src.setRGB(x, y, 0xFF000000 | (v << 16) | (v << 8) | v);
            }
        }
        rect(src, 40, 30, 20, 40, 0xFFC82828); // 深红主体

        BufferedImage out = BackgroundRemover.removeBackground(src);

        assertEquals(255, alphaAt(out, 50, 50), "主体中心不透明");
        int semi = 0;
        for (int y = 0; y < 100; y++) {
            for (int x = 38; x < 63; x++) {
                int a = alphaAt(out, x, y);
                if (a > 0 && a < 255) {
                    semi++;
                }
            }
        }
        assertTrue(semi > 0, "主体边缘应存在半透明过渡像素，实际 0 个");
    }

    @Test
    @DisplayName("背景色水滴/高光（被前景包围的背景色空洞）应被补为不透明，不被误抠")
    void enclosedBackgroundHole_filledAsForeground() {
        BufferedImage src = canvas(80, 80);
        fill(src, 0xFFC81E1E); // 红底
        rect(src, 20, 20, 40, 40, 0xFF1EC81E); // 绿块
        rect(src, 30, 30, 10, 10, 0xFFC81E1E); // 绿块中央一个红洞（模拟水滴）

        BufferedImage out = BackgroundRemover.removeBackground(src);

        assertEquals(255, alphaAt(out, 35, 35), "被前景包围的背景色空洞应补为不透明");
        assertEquals(0, alphaAt(out, 5, 5), "外部背景仍应透明");
    }

    @Test
    @DisplayName("孤立前景斑点（噪点）应被清除，不形成镂空杂质")
    void isolatedSpeckles_removed() {
        BufferedImage src = canvas(60, 60);
        fill(src, 0xFFFFFFFF); // 白底
        rect(src, 10, 10, 20, 20, 0xFF1EC81E); // 主体
        src.setRGB(45, 45, 0xFF1EC81E); // 单像素噪点
        src.setRGB(48, 20, 0xFF1EC81E); // 单像素噪点

        BufferedImage out = BackgroundRemover.removeBackground(src);

        assertEquals(255, alphaAt(out, 20, 20), "主体不透明");
        assertEquals(0, alphaAt(out, 45, 45), "孤立前景斑点应被清成背景");
        assertEquals(0, alphaAt(out, 48, 20), "孤立前景斑点应被清成背景");
    }

    @Test
    @DisplayName("入口方法：输出为合法 PNG 字节且带 alpha 通道")
    void byteEntry_returnsPngWithAlpha() throws IOException {
        BufferedImage src = canvas(50, 50);
        fill(src, 0xFFFFFFFF);
        rect(src, 15, 15, 20, 20, 0xFFC82828);

        byte[] png = BackgroundRemover.removeBackground(toBytes(src, "png"));

        assertTrue(png.length > 8 && (png[0] & 0xFF) == 0x89 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G',
                "输出应为 PNG 魔数开头");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(decoded, "PNG 应可被解码");
        assertTrue(decoded.getColorModel().hasAlpha(), "PNG 应带 alpha 通道");
        assertEquals(255, alphaAt(decoded, 25, 25));
        assertEquals(0, alphaAt(decoded, 1, 1));
    }

    @Test
    @DisplayName("输入已是透明底的 PNG：透明区域保持透明，不重复处理")
    void transparentInput_preservesTransparency() throws IOException {
        BufferedImage src = new BufferedImage(60, 60, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 60; y++) {
            for (int x = 0; x < 60; x++) {
                src.setRGB(x, y, 0x00000000); // 全透明
            }
        }
        rect(src, 20, 20, 20, 20, 0xFF1EC81E); // 不透明绿块

        byte[] png = BackgroundRemover.removeBackground(toBytes(src, "png"));
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(png));

        assertNotNull(out);
        assertEquals(0, alphaAt(out, 2, 2), "原本透明的区域应保持透明");
        assertEquals(255, alphaAt(out, 30, 30), "原本不透明区域应保持不透明");
    }

    @Test
    @DisplayName("纯色无主体图（全白 40×40）：不抛异常，整图透明（泛洪栈溢出回归）")
    void uniformImage_noForeground_allTransparent() {
        BufferedImage src = canvas(40, 40);
        fill(src, 0xFFFFFFFF);

        BufferedImage out = BackgroundRemover.removeBackground(src);

        assertEquals(0, alphaAt(out, 0, 0));
        assertEquals(0, alphaAt(out, 20, 20), "无主体时不应把任何像素判为前景");
        assertEquals(0, alphaAt(out, 39, 39));
    }

    @Test
    @DisplayName("极小图（<16px）：原样转 PNG，不抛异常")
    void tinyImage_returnedAsPng() throws IOException {
        BufferedImage src = canvas(8, 8);
        fill(src, 0xFFC81E1E);
        rect(src, 2, 2, 4, 4, 0xFF1EC81E);

        byte[] png = BackgroundRemover.removeBackground(toBytes(src, "png"));

        assertTrue(png.length > 8);
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(out);
        assertEquals(8, out.getWidth());
        assertEquals(8, out.getHeight());
    }

    @Test
    @DisplayName("无法解析的字节：抛 IOException（控制器据此返回友好错误）")
    void invalidBytes_throwIOException() {
        byte[] garbage = "这不是图片".getBytes();
        assertThrows(IOException.class, () -> BackgroundRemover.removeBackground(garbage));
    }

    @Test
    @DisplayName("超大尺寸 PNG：解码前按像素上限拒绝（防解压炸弹）")
    void oversizedPng_rejectedBeforeDecode() {
        byte[] png = pngHeader(5000, 5000);
        IOException ex = assertThrows(IOException.class, () -> BackgroundRemover.removeBackground(png));
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("尺寸过大"),
                "应命中尺寸上限而非解码失败：" + ex.getMessage());
    }

    /** 只构造 PNG 签名 + 合法 IHDR（含 CRC），不分配像素即可声明超大尺寸。 */
    private static byte[] pngHeader(int w, int h) {
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        byte[] ihdr = new byte[25];
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(ihdr);
        bb.putInt(13); // data 长度
        bb.put(new byte[]{'I', 'H', 'D', 'R'});
        bb.putInt(w);
        bb.putInt(h);
        bb.put((byte) 8); // bit depth
        bb.put((byte) 2); // color type: RGB
        bb.put((byte) 0); // compression
        bb.put((byte) 0); // filter
        bb.put((byte) 0); // interlace
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(ihdr, 4, 17); // type + data
        bb.putInt((int) crc.getValue());
        byte[] out = new byte[sig.length + ihdr.length];
        System.arraycopy(sig, 0, out, 0, sig.length);
        System.arraycopy(ihdr, 0, out, sig.length, ihdr.length);
        return out;
    }

    private static byte[] toBytes(BufferedImage img, String format) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        ImageIO.write(img, format, bos);
        return bos.toByteArray();
    }
}
