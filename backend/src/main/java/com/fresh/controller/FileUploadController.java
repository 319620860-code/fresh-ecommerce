package com.fresh.controller;

import com.fresh.common.ImageGuard;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UploadGuard;
import com.fresh.common.UploadNames;
import com.fresh.common.UserContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * 文件上传接口（图片）。
 *
 * <p>商家 / 管理员上传商品图片：文件落盘到 {@code upload.dir}/products/ 目录，
 * 该目录通过 {@code spring.web.resources.static-locations} 的 file: 映射对外暴露，
 * 返回可直接入库 product.main_image 的访问路径（如 /products/p_ab12cd34ef56.jpg）。</p>
 *
 * <p>安全策略：仅允许 JPG / PNG / WebP，大小 ≤5MB；文件名使用内容哈希，
 * 不使用客户端原始文件名，避免路径穿越与特殊字符问题，同时天然去重。</p>
 *
 * <p>视觉一致性（维度7 进阶，事前校验）：</p>
 * <ul>
 *   <li>尺寸强制 600x600 ~ 3000x3000，过小/过大直接拒绝并提示实际尺寸；</li>
 *   <li>比例偏离 0.8~1.25 时<b>自动居中裁剪为 1:1</b>（避免列表/详情变形）；</li>
 *   <li>统一输出 JPEG 并保证 ≤1MB（逐级降质重编码），透明图自动填白底。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/upload")
@RequireRole(value = {"MERCHANT", "ADMIN"}, message = "仅商家或管理员可上传图片")
public class FileUploadController {

    /** 5MB */
    private static final long MAX_SIZE = 5L * 1024 * 1024;
    /** 主图最小边长（与前端文案、镜像站一致） */
    private static final int MIN_SIDE = 600;
    /** 主图最大边长 */
    private static final int MAX_SIDE = ImageGuard.MAX_SIDE;
    /** 输出文件体积上限：1MB */
    private static final long MAX_OUTPUT_BYTES = 1024L * 1024L;
    /** 比例在此区间内视为接近 1:1，不裁剪 */
    private static final double RATIO_MIN = 0.8;
    private static final double RATIO_MAX = 1.25;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    @Autowired
    private UploadGuard uploadGuard;

    /**
     * 质检报告上传：支持 JPG / PNG / WebP / PDF，原样落盘（不做 1:1 裁剪与转码，
     * 报告需保留原始清晰度与 PDF 矢量内容）。返回可直接入库 product.quality_report_url 的访问路径。
     */
    @PostMapping("/report")
    public Result<String> uploadReport(@RequestParam("file") MultipartFile file) {
        if (!uploadGuard.allow(UserContext.getUserId(), "upload-report")) {
            return Result.error("上传过于频繁，请 1 分钟后再试");
        }
        if (file == null || file.isEmpty()) {
            return Result.error("请选择要上传的质检报告");
        }
        if (file.getSize() > MAX_SIZE) {
            return Result.error("质检报告不能超过 5MB");
        }
        String contentType = file.getContentType();
        String ext = switch (contentType == null ? "" : contentType) {
            case "image/jpeg", "image/jpg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "application/pdf" -> ".pdf";
            default -> null;
        };
        if (ext == null) {
            return Result.error("仅支持 JPG / PNG / WebP / PDF 格式的质检报告");
        }
        try {
            byte[] bytes = file.getBytes();
            // 仅信 Content-Type 会被「HTML 改头 image/png」绕过；落盘前按魔数复核真实格式
            if (!magicMatches(ext, bytes)) {
                return Result.error("文件内容与声明格式不符，请重新上传");
            }
            Path dir = Paths.get(uploadDir, "products").toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String filename = UploadNames.build("p", bytes, ext);
            Path target = dir.resolve(filename);
            // 内容哈希命名：同一报告重复上传直接复用，不再无限占空间
            if (!Files.exists(target)) {
                saveAtomically(bytes, target);
            }
            return Result.success("/products/" + filename);
        } catch (IOException e) {
            return Result.error("报告保存失败，请稍后重试");
        }
    }

    /** 按扩展名核对文件头魔数（JPG/PNG/WebP/PDF） */
    private static boolean magicMatches(String ext, byte[] b) {
        return switch (ext) {
            case ".jpg" -> b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
            case ".png" -> b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                    && (b[4] & 0xFF) == 0x0D && (b[5] & 0xFF) == 0x0A && (b[6] & 0xFF) == 0x1A && (b[7] & 0xFF) == 0x0A;
            case ".webp" -> b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                    && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
            case ".pdf" -> b.length >= 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F';
            default -> false;
        };
    }

    @PostMapping("/image")
    public Result<String> uploadImage(@RequestParam("file") MultipartFile file) {
        if (!uploadGuard.allow(UserContext.getUserId(), "upload-image")) {
            return Result.error("上传过于频繁，请 1 分钟后再试");
        }
        if (file == null || file.isEmpty()) {
            return Result.error("请选择要上传的图片");
        }
        if (file.getSize() > MAX_SIZE) {
            return Result.error("图片大小不能超过 5MB");
        }
        String contentType = file.getContentType();
        String ext = switch (contentType == null ? "" : contentType) {
            case "image/jpeg", "image/jpg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            default -> null;
        };
        if (ext == null) {
            return Result.error("仅支持 JPG / PNG / WebP 格式的图片");
        }

        try {
            byte[] bytes = file.getBytes();
            // 先只读文件头校验尺寸，再解码：防止几 KB 的压缩炸弹被展开成几百 MB
            Dimension size;
            try {
                size = ImageGuard.requireWithinLimit(bytes);
            } catch (IOException e) {
                return Result.error(e.getMessage());
            }
            int w = size.width;
            int h = size.height;
            if (w < MIN_SIDE || h < MIN_SIDE) {
                return Result.error("图片尺寸过小（" + w + "x" + h + "），主图最小 " + MIN_SIDE + "x" + MIN_SIDE);
            }

            BufferedImage src;
            try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes)) {
                src = ImageIO.read(bais);
            }
            if (src == null) {
                return Result.error("无法识别图片内容，请更换图片");
            }

            // 比例偏离时自动居中裁剪为 1:1
            double ratio = (double) w / h;
            if (ratio < RATIO_MIN || ratio > RATIO_MAX) {
                int side = Math.min(w, h);
                int x = (w - side) / 2;
                int y = (h - side) / 2;
                src = src.getSubimage(x, y, side, side);
            }

            BufferedImage rgb = toRgb(src);
            Path dir = Paths.get(uploadDir, "products").toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String filename = UploadNames.build("p", bytes, ".jpg");
            Path target = dir.resolve(filename);
            // 内容哈希命名：同一图片重复上传直接复用（不再产生重复文件）
            if (!Files.exists(target)) {
                writeJpegWithLimit(rgb, target, MAX_OUTPUT_BYTES);
            }
            return Result.success("/products/" + filename);
        } catch (CompressOversizeException e) {
            return Result.error("图片压缩后仍超过 1MB，请更换更小的图片");
        } catch (IOException e) {
            return Result.error("图片保存失败，请稍后重试");
        }
    }

    /** 转 RGB 并填白底（PNG 透明区域转 JPEG 会变黑，需先铺白）。 */
    private BufferedImage toRgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_RGB) {
            return src;
        }
        BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, src.getWidth(), src.getHeight());
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return rgb;
    }

    /**
     * 逐级降质写 JPEG，直到文件 ≤ maxBytes；写临时文件后原子替换，
     * 任何失败都不留下半截文件；全部质量档仍超限则明确报错而不是静默成功。
     */
    private void writeJpegWithLimit(BufferedImage img, Path target, long maxBytes) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + Thread.currentThread().getId());
        float[] qualities = {0.9f, 0.8f, 0.7f, 0.6f, 0.5f};
        try {
            for (float quality : qualities) {
                ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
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
            throw new CompressOversizeException();
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** 先写临时文件再原子落盘，避免异常中断留下不完整文件。 */
    private void saveAtomically(byte[] bytes, Path target) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + Thread.currentThread().getId());
        try {
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** 所有质量档压缩后仍超过上限。 */
    private static final class CompressOversizeException extends IOException {
    }
}
