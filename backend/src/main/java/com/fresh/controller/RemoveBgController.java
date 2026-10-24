package com.fresh.controller;

import com.fresh.common.BackgroundRemover;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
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
import java.util.UUID;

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

    @PostMapping("/remove-bg")
    public Result<String> removeBackground(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return Result.error("请选择要抠图的图片");
        }
        if (file.getSize() > MAX_SIZE) {
            return Result.error("图片大小不能超过 5MB");
        }
        String contentType = file.getContentType();
        if (contentType == null
                || !(contentType.equals("image/jpeg")
                || contentType.equals("image/jpg")
                || contentType.equals("image/png")
                || contentType.equals("image/webp"))) {
            return Result.error("仅支持 JPG / PNG / WebP 格式的图片");
        }
        try {
            byte[] input = file.getBytes();
            byte[] matted = BackgroundRemover.removeBackground(input);

            Path dir = Paths.get(uploadDir, "products").toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String filename = "rb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + ".png";
            Path target = dir.resolve(filename);
            Files.write(target, matted);
            return Result.success("/products/" + filename);
        } catch (IOException e) {
            // 主因：WebP 标准 ImageIO 不解码 / 文件损坏；与 FileUploadController 的降级口径一致
            return Result.error("图片解析失败，请更换 JPG / PNG 格式的图片");
        }
    }
}
