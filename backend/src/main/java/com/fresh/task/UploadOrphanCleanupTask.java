package com.fresh.task;

import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Banner;
import com.fresh.entity.BlindBox;
import com.fresh.entity.MerchantWithdrawal;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.Review;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.BannerMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.MerchantWithdrawalMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ReviewMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 上传目录孤儿文件清理：每日 04:30 清理 7 天以上、且数据库已不再引用的
 * 商品图片 / 抠图结果 / 质检报告 / 售后凭证，以及失败写入遗留的 .tmp 文件。
 *
 * <p>只处理本系统生成的文件名（内容哈希格式），不碰 classpath 静态资源；
 * 数据库读取失败时直接跳过本轮删除，避免把在用文件误删。</p>
 */
@Component
public class UploadOrphanCleanupTask {

    private static final Logger log = LoggerFactory.getLogger(UploadOrphanCleanupTask.class);

    private static final Pattern PRODUCT_FILE =
            Pattern.compile("^(p|rb)_[0-9a-f]{16}\\.(jpg|jpeg|png|webp|pdf)$");
    private static final Pattern EVIDENCE_FILE =
            Pattern.compile("^e_[0-9a-f]{16}\\.(jpg|jpeg|png|webp|pdf)$");

    private static final Duration RETENTION = Duration.ofDays(7);
    private static final Duration TMP_RETENTION = Duration.ofHours(1);

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private AfterSaleTicketMapper afterSaleTicketMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    @Autowired
    private ReviewMapper reviewMapper;

    @Autowired
    private BannerMapper bannerMapper;

    @Autowired
    private BlindBoxMapper blindBoxMapper;

    @Autowired
    private MerchantWithdrawalMapper merchantWithdrawalMapper;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    @Scheduled(cron = "0 30 4 * * ?")
    public void cleanup() {
        Set<String> referenced;
        try {
            referenced = loadReferencedFiles();
        } catch (Exception e) {
            log.warn("上传目录清理跳过：读取数据库引用失败", e);
            return;
        }

        Path products = Paths.get(uploadDir, "products").toAbsolutePath().normalize();
        Path evidence = Paths.get(uploadDir, "evidence").toAbsolutePath().normalize();
        int removedProducts = sweep(products, PRODUCT_FILE, referenced);
        int removedEvidence = sweep(evidence, EVIDENCE_FILE, referenced);
        log.info("上传目录清理完成：products={} evidence={} 保留引用文件数={}",
                removedProducts, removedEvidence, referenced.size());
    }

    private Set<String> loadReferencedFiles() {
        Set<String> referenced = new HashSet<>();
        List<Product> products = productMapper.selectList(null);
        for (Product product : products) {
            addProductReferences(referenced, product.getMainImage());
            addProductReferences(referenced, product.getQualityReportUrl());
            addProductReferences(referenced, product.getImages());
        }
        List<AfterSaleTicket> tickets = afterSaleTicketMapper.selectList(null);
        for (AfterSaleTicket ticket : tickets) {
            String urls = ticket.getEvidenceUrls();
            if (urls == null || urls.isBlank()) {
                continue;
            }
            for (String url : urls.split(",")) {
                String name = basename(url.trim());
                if (name != null) {
                    referenced.add(name);
                }
            }
        }
        // 商品主图会被商家随时替换：历史订单快照、评价晒图、活动封面/横幅仍按旧路径引用，
        // 若只登记 Product 当前字段，会把「已被替换但仍在展示」的历史图片当成孤儿删掉。
        for (OrderItem item : orderItemMapper.selectList(null)) {
            addReference(referenced, item.getProductImage());
        }
        for (Review review : reviewMapper.selectList(null)) {
            addProductReferences(referenced, review.getImages());
        }
        for (Banner banner : bannerMapper.selectList(null)) {
            addReference(referenced, banner.getImageUrl());
        }
        for (BlindBox box : blindBoxMapper.selectList(null)) {
            addReference(referenced, box.getCoverImage());
        }
        for (MerchantWithdrawal withdrawal : merchantWithdrawalMapper.selectList(null)) {
            addReference(referenced, withdrawal.getReceiptUrl());
        }
        return referenced;
    }

    private static void addReference(Set<String> referenced, String url) {
        String name = basename(url);
        if (name != null) {
            referenced.add(name);
        }
    }

    /** images 可能是逗号分隔的多张图，逐项登记 */
    private static void addProductReferences(Set<String> referenced, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        for (String item : value.split(",")) {
            String name = basename(item.trim());
            if (name != null) {
                referenced.add(name);
            }
        }
    }

    private static String basename(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        int query = url.indexOf('?');
        String path = query >= 0 ? url.substring(0, query) : url;
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private int sweep(Path dir, Pattern pattern, Set<String> referenced) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> files = stream.toList();
            Instant now = Instant.now();
            for (Path file : files) {
                String name = file.getFileName().toString();
                try {
                    if (name.endsWith(".tmp") || name.contains(".tmp-")) {
                        if (lastModifiedOlderThan(file, now, TMP_RETENTION)) {
                            Files.deleteIfExists(file);
                            removed++;
                        }
                        continue;
                    }
                    if (pattern.matcher(name).matches() && !referenced.contains(name)
                            && lastModifiedOlderThan(file, now, RETENTION)) {
                        Files.deleteIfExists(file);
                        removed++;
                    }
                } catch (IOException e) {
                    log.warn("清理上传文件失败：{}", file, e);
                }
            }
        } catch (IOException e) {
            log.warn("读取上传目录失败：{}", dir, e);
        }
        return removed;
    }

    private static boolean lastModifiedOlderThan(Path file, Instant now, Duration duration) throws IOException {
        Instant modified = Files.getLastModifiedTime(file).toInstant();
        return Duration.between(modified, now).compareTo(duration) >= 0;
    }
}
