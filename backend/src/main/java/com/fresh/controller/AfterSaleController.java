package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.AfterSaleTicketVO;
import com.fresh.service.AfterSaleService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 售后工单接口（D1，需登录）。
 *
 * <ul>
 *   <li>POST /api/aftersale/evidence：凭证图片上传（用户侧；手机拍照可小于 300px，不做主图强校验）；</li>
 *   <li>POST /api/aftersale/apply：提交工单（低风险自动退，高风险转人工）；</li>
 *   <li>GET /api/aftersale/my：我的工单列表。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/aftersale")
public class AfterSaleController {

    private static final long MAX_SIZE = 5L * 1024 * 1024;
    private static final Set<String> ALLOWED = Set.of("image/jpeg", "image/jpg", "image/png", "image/webp", "application/pdf");

    @Autowired
    private AfterSaleService afterSaleService;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    /**
     * 凭证图片上传。与商家主图上传的区别：不强制 300px 下限、不裁剪 1:1、
     * 不重压缩——证据照片要保留原始信息（EXIF 之外的像素本身）。
     */
    @PostMapping("/evidence")
    public Result<String> uploadEvidence(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return Result.error("请选择要上传的凭证图片");
        }
        if (file.getSize() > MAX_SIZE) {
            return Result.error("图片大小不能超过 5MB");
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
            return Result.error("仅支持 JPG / PNG / WebP / PDF 格式的凭证图片");
        }
        try {
            byte[] bytes = file.getBytes();
            // PDF 为文档，原样保存不做图片像素校验；图片需校验真实内容
            if (!".pdf".equals(ext) && !isRealImage(bytes, ext)) {
                return Result.error("无法识别图片内容，请更换图片");
            }
            Path dir = Paths.get(uploadDir, "evidence").toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String filename = "e_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + ext;
            Files.write(dir.resolve(filename), bytes);
            return Result.success("/evidence/" + filename);
        } catch (Exception e) {
            return Result.error("凭证保存失败，请稍后重试");
        }
    }

    /**
     * 按内容而不只按 Content-Type 判断：伪装成 image/png 的任意文件不应落盘成可访问资源。
     * WebP 无内置 ImageIO 解码器，退回校验 RIFF/WEBP 文件头。
     */
    private boolean isRealImage(byte[] bytes, String ext) {
        if (".webp".equals(ext)) {
            return bytes.length >= 12
                    && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                    && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
        }
        try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
            return ImageIO.read(in) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** 提交售后工单 */
    @PostMapping("/apply")
    public Result<AfterSaleTicketVO> apply(@Valid @RequestBody AfterSaleApplyForm form) {
        return Result.success(afterSaleService.apply(currentUserId(), form));
    }

    /** 我的售后工单 */
    @GetMapping("/my")
    public Result<List<AfterSaleTicketVO>> my() {
        return Result.success(afterSaleService.myTickets(currentUserId()));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }
}
