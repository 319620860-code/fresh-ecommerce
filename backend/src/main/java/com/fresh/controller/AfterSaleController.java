package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.ImageGuard;
import com.fresh.common.Result;
import com.fresh.common.UploadGuard;
import com.fresh.common.UploadNames;
import com.fresh.common.UserContext;
import com.fresh.component.RecentEvidenceRegistry;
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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;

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

    @Autowired
    private UploadGuard uploadGuard;

    @Autowired
    private RecentEvidenceRegistry recentEvidenceRegistry;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    /**
     * 凭证图片上传。与商家主图上传的区别：不强制 300px 下限、不裁剪 1:1、
     * 不重压缩——证据照片要保留原始信息（EXIF 之外的像素本身）。
     */
    @PostMapping("/evidence")
    public Result<String> uploadEvidence(@RequestParam("file") MultipartFile file) {
        if (!uploadGuard.allow(UserContext.getUserId(), "aftersale-evidence")) {
            return Result.error("上传过于频繁，请 1 分钟后再试");
        }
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
            // PDF 校验文件头；图片先读头校验尺寸再解码，避免压缩炸弹
            validateEvidence(bytes, ext);
            Path dir = Paths.get(uploadDir, "evidence").toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String filename = UploadNames.build("e", bytes, ext);
            Path target = dir.resolve(filename);
            // 内容哈希命名：同一凭证重复上传直接复用
            if (!Files.exists(target)) {
                saveAtomically(bytes, target);
            }
            // 工单尚未提交时也要允许上传人预览，登记 24 小时临时归属
            recentEvidenceRegistry.mark(filename, UserContext.getUserId());
            return Result.success("/evidence/" + filename);
        } catch (IOException e) {
            return Result.error(e.getMessage());
        } catch (Exception e) {
            return Result.error("凭证保存失败，请稍后重试");
        }
    }

    /**
     * 按真实内容校验凭证：伪装成 image/png 的任意文件不应落盘成可访问资源。
     * WebP 无内置 ImageIO 解码器，退回校验 RIFF/WEBP 文件头；PDF 校验 %PDF 魔数。
     */
    private void validateEvidence(byte[] bytes, String ext) throws IOException {
        switch (ext) {
            case ".pdf" -> {
                if (bytes.length < 4 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
                    throw new IOException("文件内容与声明格式不符，请重新上传");
                }
            }
            case ".webp" -> {
                if (bytes.length < 12
                        || bytes[0] != 'R' || bytes[1] != 'I' || bytes[2] != 'F' || bytes[3] != 'F'
                        || bytes[8] != 'W' || bytes[9] != 'E' || bytes[10] != 'B' || bytes[11] != 'P') {
                    throw new IOException("文件内容与声明格式不符，请重新上传");
                }
            }
            default -> {
                // 只读文件头拿宽高，超限直接拒绝，不分配像素内存
                ImageGuard.requireWithinLimit(bytes);
                try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
                    if (ImageIO.read(in) == null) {
                        throw new IOException("无法识别图片内容，请更换图片");
                    }
                }
            }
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
