package com.fresh.controller;

import com.fresh.common.BackgroundRemover;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * AI 抠图接口（背景去除）。
 *
 * <p>契约：客户端上传商品图（JPG/PNG/WebP，≤5MB），返回去除背景后的透明底 PNG
 * 访问路径（如 /products/rb_xxx.png），可直接入库 product.main_image。</p>
 *
 * <p><b>实现说明</b>：抠图由 {@link BackgroundRemover} 完成——纯 JDK 零依赖的经典
 * 背景去除算法（边界采样 + K-Means 背景色建模 + 软阈值 alpha + 泛洪补洞 + 边缘羽化），
 * 不调用外部服务、不引第三方 SDK，适合商品摄影常见的纯色 / 浅色 / 渐变背景；接口签名、
 * 鉴权、尺寸校验、落盘、返回协议均保持稳定。若后续要升级到深度学习分割（remove.bg /
 * U2-Net 等），只需替换 {@code BackgroundRemover} 的内部实现，本类无需改动。</p>
 *
 * <p>已知边界：标准 ImageIO 不解码 WebP，上传 WebP 会在解析步骤失败并返回明确错误；
 * 复杂实景背景的去背效果有限（算法适用边界详见 {@link BackgroundRemover} 类注释）。</p>
 */
@RestController
@RequestMapping("/api/upload")
@RequireRole(value = {"MERCHANT", "ADMIN"}, message = "仅商家或管理员可使用抠图")
public class RemoveBgController {

    private static final long MAX_SIZE = 5L * 1024 * 1024;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    @Autowired
    private UploadGuard uploadGuard;

    @PostMapping("/remove-bg")
    public Result<String> removeBackground(@RequestParam("file") MultipartFile file) {
        if (!uploadGuard.allow(UserContext.getUserId(), "upload-remove-bg")) {
            return Result.error("上传过于频繁，请 1 分钟后再试");
        }
        if (file == null || file.isEmpty()) {
            return Result.error("请选择要抠图的图片");
        }
        if (file.getSize() > MAX_SIZE) {
            return Result.error("图片大小不能超过 5MB");
        }
        byte[] input;
        try {
            input = file.getBytes();
        } catch (IOException e) {
            return Result.error("图片读取失败，请重试");
        }
        // 以文件头魔数为准：部分客户端（curl / 移动端）把 PNG 声明成 application/octet-stream，
        // 仅信 Content-Type 会把合法图片误拒；判定口径与镜像 remove-bg 保持一致。
        if (sniffImageType(input) == null) {
            return Result.error("仅支持 JPG / PNG / WebP 格式的图片");
        }
        try {
            byte[] matted = BackgroundRemover.removeBackground(input);

            Path dir = Paths.get(uploadDir, "products").toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String filename = UploadNames.build("rb", matted, ".png");
            Path target = dir.resolve(filename);
            if (!Files.exists(target)) {
                Path tmp = dir.resolve(filename + ".tmp-" + Thread.currentThread().getId());
                try {
                    Files.write(tmp, matted);
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            return Result.success("/products/" + filename);
        } catch (IOException e) {
            // 主因：WebP 标准 ImageIO 不解码 / 文件损坏；与 FileUploadController 的降级口径一致
            return Result.error("图片解析失败，请更换 JPG / PNG 格式的图片");
        }
    }

    /** 按文件头识别 JPG / PNG / WebP；未知返回 null（与镜像 remove-bg 的魔数判定同口径）。 */
    private static String sniffImageType(byte[] b) {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) {
            return "image/png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }
}
