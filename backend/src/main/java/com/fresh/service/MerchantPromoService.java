package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fresh.common.BizException;
import com.fresh.common.ImageGuard;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantPromo;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantPromoMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 店铺宣传页配置：进店链接、页尾二维码与分槽宣传图。
 */
@Service
public class MerchantPromoService {

    private static final Set<String> IMG_SLOTS = Set.of(
            "hero", "cat-fruit", "cat-egg", "cat-veg", "cat-seafood", "cat-dumpling", "cat-milk");
    private static final long MAX_FILE = 2L * 1024 * 1024;
    private static final int MIN_SIDE = 300;
    private static final int MAX_SIDE = 3000;
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final TypeReference<Map<String, Map<String, String>>> IMG_TYPE = new TypeReference<>() {
    };

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private MerchantPromoMapper promoMapper;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    public Map<String, Object> getSettings(Long userId) {
        Merchant m = requireMerchant(userId);
        return payload(m, find(m.getId()));
    }

    public Map<String, Object> saveLink(Long userId, String link) {
        Merchant m = requireMerchant(userId);
        MerchantPromo promo = find(m.getId());
        String trimmed = link == null ? "" : link.trim();
        if (!trimmed.isEmpty()) {
            String lower = trimmed.toLowerCase();
            if (!(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("weixin://"))) {
                throw new BizException("进店链接须以 http://、https:// 或 weixin:// 开头");
            }
            if (trimmed.length() > 500) {
                throw new BizException("进店链接过长（≤500 字符）");
            }
            promo = ensure(promo, m.getId());
            promo.setLink(trimmed);
            promo.setUpdatedAt(LocalDateTime.now());
            save(promo);
        }
        return payload(m, promo);
    }

    public Map<String, Object> uploadQr(Long userId, MultipartFile file) {
        Merchant m = requireMerchant(userId);
        byte[] bytes = readBytes(file, "请选择要上传的二维码图片");
        String ext = sniffExt(bytes);
        if (ext == null) {
            throw new BizException("仅支持 PNG / JPG / WebP 格式，建议使用白底方形码");
        }
        // 二维码不解码使用，但同样要先读头限制尺寸，避免几 KB 的极端大图落盘
        if (!".webp".equals(ext)) {
            try {
                ImageGuard.requireWithinLimit(bytes);
            } catch (IOException e) {
                throw new BizException(e.getMessage());
            }
        }
        MerchantPromo promo = ensure(find(m.getId()), m.getId());
        deleteMatching(Pattern.compile("^promo-qr(-" + m.getId() + ")?\\.(png|jpe?g|webp)$"), null);
        String name = "promo-qr-" + m.getId() + ext;
        write(name, bytes);
        promo.setQrFile(name);
        promo.setUpdatedAt(LocalDateTime.now());
        save(promo);
        return payload(m, promo);
    }

    public Map<String, Object> clearQr(Long userId) {
        Merchant m = requireMerchant(userId);
        MerchantPromo promo = find(m.getId());
        if (promo != null && promo.getQrFile() != null) {
            deleteQuietly(promo.getQrFile());
            LocalDateTime now = LocalDateTime.now();
            // updateById 默认忽略 null 字段，清除必须显式 SET qr_file = NULL
            promoMapper.update(null, new LambdaUpdateWrapper<MerchantPromo>()
                    .eq(MerchantPromo::getMerchantId, m.getId())
                    .set(MerchantPromo::getQrFile, null)
                    .set(MerchantPromo::getUpdatedAt, now));
            promo.setQrFile(null);
            promo.setUpdatedAt(now);
        }
        return payload(m, promo);
    }

    public Map<String, Object> uploadImg(Long userId, String slot, MultipartFile file) {
        Merchant m = requireMerchant(userId);
        if (slot == null || !IMG_SLOTS.contains(slot)) {
            throw new BizException("未知的图片位置");
        }
        byte[] bytes = readBytes(file, "请选择要上传的图片");
        String ext = sniffExt(bytes);
        if (ext == null) {
            throw new BizException("仅支持 PNG / JPG / WebP 格式");
        }
        validateImageSize(bytes);
        MerchantPromo promo = ensure(find(m.getId()), m.getId());
        Map<String, Map<String, String>> imgs = readImgs(promo);
        deleteMatching(Pattern.compile("^promo-img-" + m.getId() + "-" + slot + "\\.(png|jpe?g|webp)$"), null);
        String name = "promo-img-" + m.getId() + "-" + slot + ext;
        write(name, bytes);
        String now = LocalDateTime.now().format(FMT);
        Map<String, String> rec = new LinkedHashMap<>();
        rec.put("file", name);
        rec.put("updatedAt", now);
        imgs.put(slot, rec);
        promo.setImgsJson(writeImgs(imgs));
        promo.setUpdatedAt(LocalDateTime.now());
        save(promo);
        return payload(m, promo);
    }

    public Map<String, Object> clearImg(Long userId, String slot) {
        Merchant m = requireMerchant(userId);
        if (slot == null || !IMG_SLOTS.contains(slot)) {
            throw new BizException("未知的图片位置");
        }
        MerchantPromo promo = find(m.getId());
        if (promo != null) {
            Map<String, Map<String, String>> imgs = readImgs(promo);
            Map<String, String> rec = imgs.remove(slot);
            if (rec != null && rec.get("file") != null) {
                deleteQuietly(rec.get("file"));
            }
            promo.setImgsJson(writeImgs(imgs));
            promo.setUpdatedAt(LocalDateTime.now());
            save(promo);
        }
        return payload(m, promo);
    }

    /** 公开二维码文件；shop 为空时回退第一家已配置商家 */
    public PromoFile findQr(Long shopId) {
        MerchantPromo promo = shopId == null ? firstWithQr() : find(shopId);
        if (promo == null || promo.getQrFile() == null) {
            return null;
        }
        return file(promo.getQrFile());
    }

    /** 公开宣传图；shop 为空时回退第一家配置了该图片位的商家 */
    public PromoFile findImg(Long shopId, String slot) {
        if (slot == null || !IMG_SLOTS.contains(slot)) {
            return null;
        }
        MerchantPromo promo;
        if (shopId != null) {
            promo = find(shopId);
        } else {
            promo = firstWithImg(slot);
        }
        if (promo == null) {
            return null;
        }
        Map<String, String> rec = readImgs(promo).get(slot);
        if (rec == null || rec.get("file") == null) {
            return null;
        }
        return file(rec.get("file"));
    }

    public record PromoFile(Path path, String contentType) {
    }

    // ---------- 内部 ----------

    private Merchant requireMerchant(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m;
    }

    private MerchantPromo find(Long merchantId) {
        return promoMapper.selectOne(new LambdaQueryWrapper<MerchantPromo>()
                .eq(MerchantPromo::getMerchantId, merchantId).last("limit 1"));
    }

    private MerchantPromo firstWithQr() {
        for (MerchantPromo p : promoMapper.selectList(new LambdaQueryWrapper<MerchantPromo>()
                .isNotNull(MerchantPromo::getQrFile).orderByAsc(MerchantPromo::getMerchantId))) {
            if (p.getQrFile() != null) {
                return p;
            }
        }
        return null;
    }

    private MerchantPromo firstWithImg(String slot) {
        for (MerchantPromo p : promoMapper.selectList(new LambdaQueryWrapper<MerchantPromo>()
                .orderByAsc(MerchantPromo::getMerchantId))) {
            if (readImgs(p).containsKey(slot)) {
                return p;
            }
        }
        return null;
    }

    private MerchantPromo ensure(MerchantPromo promo, Long merchantId) {
        if (promo != null) {
            return promo;
        }
        MerchantPromo created = new MerchantPromo();
        created.setMerchantId(merchantId);
        created.setUpdatedAt(LocalDateTime.now());
        promoMapper.insert(created);
        return created;
    }

    private void save(MerchantPromo promo) {
        promoMapper.updateById(promo);
    }

    private Map<String, Object> payload(Merchant m, MerchantPromo promo) {
        String link = promo == null ? null : promo.getLink();
        String qrFile = promo == null ? null : promo.getQrFile();
        String updatedAt = promo == null || promo.getUpdatedAt() == null ? null : promo.getUpdatedAt().format(FMT);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("merchantId", m.getId());
        row.put("shopName", m.getShopName());
        row.put("link", link);
        row.put("qr", qrFile == null ? null
                : "/api/public/promo-qr?shop=" + m.getId() + "&v=" + encode(updatedAt));
        row.put("hasPromo", true);
        row.put("personalized", link != null || qrFile != null);
        Map<String, String> imgs = new LinkedHashMap<>();
        if (promo != null) {
            Map<String, Map<String, String>> stored = readImgs(promo);
            for (String slot : IMG_SLOTS) {
                Map<String, String> rec = stored.get(slot);
                if (rec != null && rec.get("file") != null) {
                    imgs.put(slot, "/api/public/promo-img?shop=" + m.getId() + "&slot=" + slot
                            + "&v=" + encode(rec.get("updatedAt")));
                }
            }
        }
        row.put("imgs", imgs);
        row.put("updatedAt", updatedAt);
        return row;
    }

    private Map<String, Map<String, String>> readImgs(MerchantPromo promo) {
        if (promo == null || promo.getImgsJson() == null || promo.getImgsJson().isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(promo.getImgsJson(), IMG_TYPE);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String writeImgs(Map<String, Map<String, String>> imgs) {
        try {
            return objectMapper.writeValueAsString(imgs);
        } catch (Exception e) {
            throw new BizException("宣传页配置保存失败");
        }
    }

    private byte[] readBytes(MultipartFile file, String emptyMessage) {
        if (file == null || file.isEmpty()) {
            throw new BizException(emptyMessage);
        }
        if (file.getSize() > MAX_FILE) {
            throw new BizException("图片不能超过 2MB");
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new BizException("图片读取失败，请重试");
        }
    }

    private String sniffExt(byte[] b) {
        if (b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return ".png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return ".jpg";
        }
        if (b.length >= 12 && "RIFF".equals(new String(b, 0, 4, StandardCharsets.ISO_8859_1))
                && "WEBP".equals(new String(b, 8, 4, StandardCharsets.ISO_8859_1))) {
            return ".webp";
        }
        return null;
    }

    private void validateImageSize(byte[] bytes) {
        // 先只读文件头拿宽高，再解码：避免几 KB 压缩图片展开成几百 MB
        try {
            if (ImageGuard.dimensions(bytes) == null) {
                // WebP 等 ImageIO 默认不支持的格式：已通过文件头校验，放行
                return;
            }
            ImageGuard.requireWithinLimit(bytes);
        } catch (IOException e) {
            throw new BizException(e.getMessage());
        }
        try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
            BufferedImage img = ImageIO.read(in);
            if (img == null) {
                throw new BizException("无法识别图片内容，请更换图片");
            }
            int w = img.getWidth();
            int h = img.getHeight();
            if (w < MIN_SIDE || h < MIN_SIDE) {
                throw new BizException("图片尺寸过小（建议 ≥600×600，至少 300×300）");
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException("无法识别图片内容，请更换图片");
        }
    }

    private Path promoDir() {
        return Paths.get(uploadDir, "promo").toAbsolutePath().normalize();
    }

    private void write(String name, byte[] bytes) {
        try {
            Path dir = promoDir();
            Files.createDirectories(dir);
            Path target = dir.resolve(name).normalize();
            if (!target.startsWith(dir)) {
                throw new BizException("非法的文件名");
            }
            Files.write(target, bytes);
        } catch (IOException e) {
            throw new BizException("图片保存失败，请稍后重试");
        }
    }

    private void deleteMatching(Pattern pattern, String keep) {
        Path dir = promoDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach((p) -> {
                String name = p.getFileName().toString();
                if (!name.equals(keep) && pattern.matcher(name).matches()) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // 旧文件删除失败不影响新文件生效
                    }
                }
            });
        } catch (IOException ignored) {
            // 目录不可读时跳过清理
        }
    }

    private void deleteQuietly(String name) {
        Path dir = promoDir();
        Path target = dir.resolve(name).normalize();
        if (!target.startsWith(dir)) {
            return;
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException ignored) {
            // 文件可能已不存在
        }
    }

    private PromoFile file(String name) {
        Path dir = promoDir();
        Path target = dir.resolve(name).normalize();
        if (!target.startsWith(dir) || !Files.isRegularFile(target)) {
            return null;
        }
        String lower = name.toLowerCase();
        String type = lower.endsWith(".png") ? "image/png"
                : lower.endsWith(".webp") ? "image/webp" : "image/jpeg";
        return new PromoFile(target, type);
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
