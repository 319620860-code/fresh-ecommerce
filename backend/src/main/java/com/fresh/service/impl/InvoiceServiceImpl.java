package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.InvoiceForm;
import com.fresh.entity.Invoice;
import com.fresh.entity.Order;
import com.fresh.entity.User;
import com.fresh.mapper.InvoiceMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.InvoiceService;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 电子发票服务实现（P3-3）。
 */
@Service
public class InvoiceServiceImpl implements InvoiceService {

    @Autowired
    private InvoiceMapper invoiceMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private com.fresh.service.OrderService orderService;
    @Autowired
    private com.fresh.service.EmailService emailService;

    @Override
    @Transactional
    public Invoice apply(Long userId, InvoiceForm form) {
        if (form == null || form.getOrderNo() == null || form.getOrderNo().isBlank()) {
            throw new BizException("请指定要开票的订单");
        }
        // FOR UPDATE 锁订单行：一单一票的 selectCount→insert 是先查后插（invoice 表无
        // order_id 唯一键，红冲重开语义加不了），并发双开会同时通过检查各插一张（红队
        // BIZ-47d 取证：同单同秒两张 APPLIED）。锁到事务提交，第二个并发进来时已能
        // 数到有效票被拒；订单不存在/非本人时同样拒绝，锁不会放大越权信息。
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, form.getOrderNo()).last("limit 1 for update"));
        if (order == null || !userId.equals(order.getUserId())) {
            throw new BizException("订单不存在");
        }
        // 只有「钱已到账」的订单才能开票；CREATED 未付款、CANCELLED 已退款的不行
        if (!("PAID".equals(order.getStatus()) || "SHIPPED".equals(order.getStatus())
                || "DELIVERED".equals(order.getStatus()) || "COMPLETED".equals(order.getStatus()))) {
            throw new BizException("当前订单状态不可开票（需已支付且未全额退款）");
        }
        // 开票金额 = 实付 - 已退款/已补偿（含缺重补差）。只扣 partialRefundAmount 会让
        // 拿到补差的订单仍按原实付开票，票面高于净支付额（红队 T11）
        BigDecimal amount = orderService.compensableRemaining(order.getId());
        if (amount.signum() <= 0) {
            throw new BizException("该订单已全额退款，无可开票金额");
        }
        // 一单一票：同一订单只允许一张有效票（红冲后可重开）
        Long existed = invoiceMapper.selectCount(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getOrderId, order.getId())
                .ne(Invoice::getStatus, "CANCELLED"));
        if (existed != null && existed > 0) {
            throw new BizException("该订单已申请过发票，如需重开请先红冲原票");
        }
        String type = "COMPANY".equalsIgnoreCase(form.getType()) ? "COMPANY" : "PERSONAL";
        String title = form.getTitle() == null ? "" : form.getTitle().trim();
        if (title.isEmpty()) {
            throw new BizException("请填写发票抬头");
        }
        if ("COMPANY".equals(type)) {
            String taxNo = form.getTaxNo() == null ? "" : form.getTaxNo().trim();
            if (taxNo.isEmpty()) {
                throw new BizException("企业抬头必须填写纳税人识别号");
            }
            form.setTaxNo(taxNo);
        }
        Invoice inv = new Invoice();
        inv.setOrderId(order.getId());
        inv.setOrderNo(order.getOrderNo());
        inv.setUserId(userId);
        inv.setMerchantId(order.getMerchantId());
        inv.setType(type);
        inv.setTitle(title);
        inv.setTaxNo("COMPANY".equals(type) ? form.getTaxNo() : null);
        inv.setContent(form.getContent() == null || form.getContent().isBlank()
                ? "生鲜商品" : form.getContent().trim());
        inv.setAmount(amount);
        inv.setStatus("APPLIED");
        inv.setRemark(form.getRemark());
        inv.setApplyTime(LocalDateTime.now());
        invoiceMapper.insert(inv);
        // 站内信：通知平台管理员有新发票待开具（与 mock 实现同契约）
        List<User> admins = userMapper.selectList(new LambdaQueryWrapper<User>().eq(User::getRole, "ADMIN"));
        for (User admin : admins) {
            notificationService.create(admin.getId(), "INVOICE", "新发票待开具",
                    String.format("用户「%s」申请开票 ¥%s（订单 %s），请及时处理", title, amount.toPlainString(), order.getOrderNo()),
                    "INV_APPLY:" + inv.getId(), "/admin/finance");
        }
        return inv;
    }

    @Override
    public List<Invoice> listMine(Long userId) {
        return invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getUserId, userId)
                .orderByDesc(Invoice::getId)
                .last("limit 100"));
    }

    @Override
    public Invoice byOrderNo(Long userId, String orderNo) {
        return invoiceMapper.selectOne(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getOrderNo, orderNo)
                .eq(Invoice::getUserId, userId)
                .ne(Invoice::getStatus, "CANCELLED")
                .orderByDesc(Invoice::getId)
                .last("limit 1"));
    }

    @Override
    public List<Invoice> listAll(String status) {
        LambdaQueryWrapper<Invoice> q = new LambdaQueryWrapper<Invoice>()
                .orderByDesc(Invoice::getId)
                .last("limit 200");
        if (status != null && !status.isBlank()) {
            q.eq(Invoice::getStatus, status);
        }
        return invoiceMapper.selectList(q);
    }

    @Override
    @Transactional
    public Invoice issue(Long invoiceId) {
        Invoice inv = invoiceMapper.selectById(invoiceId);
        if (inv == null) {
            throw new BizException("发票不存在");
        }
        if ("ISSUED".equals(inv.getStatus())) {
            throw new BizException("该发票已开具，请勿重复操作");
        }
        if (!"APPLIED".equals(inv.getStatus())) {
            throw new BizException("该发票已红冲，无法开具");
        }
        // 开具时刻二次核算：申请后发生的退款/赔付会让存档金额偏离净支付额（T14）
        BigDecimal net = orderService.compensableRemaining(inv.getOrderId());
        if (net.signum() <= 0) {
            throw new BizException("该订单已全额退款，无可开票金额");
        }
        String invoiceNo = "FP" + new java.text.SimpleDateFormat("yyyyMMddHHmmss")
                .format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 6).toUpperCase();
        int rows = invoiceMapper.update(null, new LambdaUpdateWrapper<Invoice>()
                .eq(Invoice::getId, invoiceId)
                .eq(Invoice::getStatus, "APPLIED")
                .set(Invoice::getStatus, "ISSUED")
                .set(Invoice::getAmount, net)
                .set(Invoice::getInvoiceNo, invoiceNo)
                .set(Invoice::getIssueTime, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("发票状态已变更，请刷新后重试");
        }
        // 站内信：通知用户发票已开具，可到我的发票查看/下载
        notificationService.create(inv.getUserId(), "INVOICE", "发票已开具",
                String.format("您的电子发票已开好（号码 %s，金额 ¥%s），前往「我的发票」查看下载",
                        invoiceNo, nz(inv.getAmount()).toPlainString()),
                "INV_ISSUED:" + inv.getId(), "/invoices");
        mailToUser(inv.getUserId(), "【鲜达生鲜】电子发票已开具 " + invoiceNo,
                String.format("您的电子发票已开具：%n%n订单号：%s%n发票号码：%s%n开票金额：¥%s%n抬头：%s%n%n"
                                + "请前往「我的发票」页面查看并下载票据图片。",
                        inv.getOrderNo(), invoiceNo, nz(inv.getAmount()).toPlainString(),
                        inv.getTitle() == null ? "个人" : inv.getTitle()));
        return invoiceMapper.selectById(invoiceId);
    }

    @Override
    @Transactional
    public void cancel(Long invoiceId, String reason) {
        Invoice inv = invoiceMapper.selectById(invoiceId);
        if (inv == null) {
            throw new BizException("发票不存在");
        }
        if (!"ISSUED".equals(inv.getStatus())) {
            throw new BizException("只有已开具的发票可以红冲");
        }
        int rows = invoiceMapper.update(null, new LambdaUpdateWrapper<Invoice>()
                .eq(Invoice::getId, invoiceId)
                .eq(Invoice::getStatus, "ISSUED")
                .set(Invoice::getStatus, "CANCELLED")
                .set(Invoice::getCancelTime, LocalDateTime.now())
                .set(Invoice::getRemark, reason == null || reason.isBlank() ? "手工红冲" : reason.trim()));
        if (rows == 0) {
            throw new BizException("发票状态已变更，请刷新后重试");
        }
        // 站内信：通知用户原票已红冲作废，可重新申请
        notificationService.create(inv.getUserId(), "INVOICE", "发票已作废",
                String.format("订单 %s 的发票（号码 %s）已红冲作废%s，如需开票请重新申请",
                        inv.getOrderNo(), inv.getInvoiceNo() == null ? "无" : inv.getInvoiceNo(),
                        reason == null || reason.isBlank() ? "" : "：" + reason.trim()),
                "INV_CANCEL:" + inv.getId(), "/invoices");
        mailToUser(inv.getUserId(), "【鲜达生鲜】电子发票已红冲 " + (inv.getInvoiceNo() == null ? "" : inv.getInvoiceNo()),
                String.format("订单 %s 的发票（号码 %s）已红冲作废%s。如需开票请在「我的发票」重新申请。",
                        inv.getOrderNo(), inv.getInvoiceNo() == null ? "无" : inv.getInvoiceNo(),
                        reason == null || reason.isBlank() ? "" : "：" + reason.trim()));
    }

    /**
     * 发票结果邮件送达：用户绑定了邮箱才发；投递失败只记日志，绝不影响开票状态
     * （站内信是必达通道，邮件是增强通道，与演示镜像 routes/admin.js 同一口径）。
     */
    private void mailToUser(Long userId, String subject, String content) {
        try {
            User user = userId == null ? null : userMapper.selectById(userId);
            if (user == null || user.getEmail() == null || user.getEmail().isBlank()) {
                return;
            }
            emailService.send(user.getEmail(), subject,
                    content + "\n\n—— 鲜达生鲜（系统自动发送，请勿直接回复）");
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(InvoiceServiceImpl.class)
                    .warn("发票邮件投递失败 userId={}: {}", userId, e.getMessage());
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
