package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.ImageAuditVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Notification;
import com.fresh.entity.Product;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.NotificationMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.ImageAuditService;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 商品图视觉一致性巡检实现。
 *
 * <p>校验规则（服务端，无需前端参与）：</p>
 * <ul>
 *   <li>尺寸过小：宽或高 &lt; 300px（列表/详情展示会糊）</li>
 *   <li>尺寸过大：宽或高 &gt; 3000px（移动端解码内存浪费）</li>
 *   <li>比例偏离：宽高比不在 [0.8, 1.25]（建议 1:1 主图）</li>
 *   <li>文件过大：&gt; 1MB</li>
 *   <li>无法读取：文件缺失或非图片</li>
 * </ul>
 */
@Service
public class ImageAuditServiceImpl implements ImageAuditService {

    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private NotificationService notificationService;

    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    private static final int MIN_SIDE = 300;
    private static final int MAX_SIDE = 3000;
    private static final double RATIO_MIN = 0.8;
    private static final double RATIO_MAX = 1.25;
    private static final long MAX_BYTES = 1024L * 1024L;

    @Override
    public ImageAuditVO merchantAudit(Long userId) {
        Merchant merchant = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, userId).last("limit 1"));
        if (merchant == null) {
            throw new BizException("商家不存在");
        }
        return audit(merchant.getId());
    }

    @Override
    public ImageAuditVO platformAudit() {
        return audit(null);
    }

    @Override
    public ImageAuditVO.NotifyResult notifyIssues(List<Long> productIds) {
        List<ImageAuditVO.Issue> targets = platformAudit().getIssues();
        if (productIds != null && !productIds.isEmpty()) {
            Set<Long> ids = new HashSet<>(productIds);
            targets = targets.stream().filter(i -> ids.contains(i.getProductId())).toList();
        }

        ImageAuditVO.NotifyResult result = new ImageAuditVO.NotifyResult();
        for (ImageAuditVO.Issue issue : targets) {
            Product p = productMapper.selectById(issue.getProductId());
            Merchant m = p == null ? null : merchantMapper.selectById(p.getMerchantId());
            if (m == null || m.getUserId() == null) {
                result.setSkipped(result.getSkipped() + 1);
                continue;
            }
            String bizNo = "IMAGE_AUDIT:" + p.getId();
            Long existed = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                    .eq(Notification::getBizNo, bizNo));
            if (existed != null && existed > 0) {
                // 同一商品只提醒一次，重复点击不刷屏
                result.setSkipped(result.getSkipped() + 1);
                continue;
            }
            notificationService.create(m.getUserId(), "IMAGE_AUDIT", "商品图质量整改提醒",
                    String.format("商品「%s」主图不合规（%s），请前往商品管理更换主图：≥300px、建议 1:1、≤1MB。",
                            p.getName(), String.join("、", issue.getProblems())),
                    bizNo, "/merchant/products");
            result.setNotified(result.getNotified() + 1);
        }
        return result;
    }

    private ImageAuditVO audit(Long merchantId) {
        LambdaQueryWrapper<Product> wrapper = new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1);
        if (merchantId != null) {
            wrapper.eq(Product::getMerchantId, merchantId);
        }
        List<Product> products = productMapper.selectList(wrapper);

        int total = 0;
        int passed = 0;
        List<ImageAuditVO.Issue> issues = new ArrayList<>();

        for (Product p : products) {
            String img = p.getMainImage();
            // 仅审计本地图片引用（/ 开头）；emoji、外链不参与本地文件校验
            if (img == null || !img.startsWith("/")) {
                continue;
            }
            total++;
            List<String> problems = new ArrayList<>();
            Dim dim = readDimension(img);
            if (dim == null) {
                problems.add("无法读取");
            } else {
                if (dim.w() < MIN_SIDE || dim.h() < MIN_SIDE) {
                    problems.add("尺寸过小 (<300px)");
                }
                if (dim.w() > MAX_SIDE || dim.h() > MAX_SIDE) {
                    problems.add("尺寸过大 (>3000px)");
                }
                double ratio = (double) dim.w() / dim.h();
                if (ratio < RATIO_MIN || ratio > RATIO_MAX) {
                    problems.add("比例偏离 (建议 1:1)");
                }
                if (dim.size() > MAX_BYTES) {
                    problems.add("文件过大 (>1MB)");
                }
            }
            if (problems.isEmpty()) {
                passed++;
            } else {
                ImageAuditVO.Issue issue = new ImageAuditVO.Issue();
                issue.setProductId(p.getId());
                issue.setProductName(p.getName());
                issue.setImage(img);
                if (dim != null) {
                    issue.setWidth(dim.w());
                    issue.setHeight(dim.h());
                    issue.setSizeBytes(dim.size());
                }
                issue.setProblems(problems);
                issues.add(issue);
            }
        }

        ImageAuditVO vo = new ImageAuditVO();
        vo.setTotal(total);
        vo.setPassed(passed);
        vo.setFailed(total - passed);
        vo.setPassRate(total > 0 ? Math.round(passed * 1000.0 / total) / 10.0 : 100.0);
        vo.setIssues(issues);
        return vo;
    }

    /** 读取图片尺寸与体积：先查上传目录（文件系统），再查 classpath static（内置图 / jar 内）。 */
    private Dim readDimension(String img) {
        // 库内图片地址只应是绝对路径；含 .. 或反斜杠的值不得参与文件系统/classpath 拼接
        if (img == null || !img.startsWith("/") || img.contains("..") || img.contains("\\")) {
            return null;
        }
        String rel = img.substring(1);
        try {
            Path root = Paths.get(uploadDir).toAbsolutePath().normalize();
            Path uploaded = root.resolve(rel).normalize();
            if (uploaded.startsWith(root) && Files.exists(uploaded)) {
                try (InputStream in = Files.newInputStream(uploaded)) {
                    BufferedImage b = ImageIO.read(in);
                    return b == null ? null : new Dim(b.getWidth(), b.getHeight(), Files.size(uploaded));
                }
            }
            ClassPathResource resource = new ClassPathResource("static" + img);
            if (resource.exists()) {
                try (InputStream in = resource.getInputStream()) {
                    BufferedImage b = ImageIO.read(in);
                    return b == null ? null : new Dim(b.getWidth(), b.getHeight(), resource.contentLength());
                }
            }
        } catch (Exception ignored) {
            // 读取失败由上层标记「无法读取」
        }
        return null;
    }

    private record Dim(int w, int h, long size) {
    }
}
