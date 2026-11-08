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

    /** 与 invoice 表字段长度一致，提前校验避免 500 / 截断 */
    private static final int MAX_TITLE_LEN = 200;
    private static final int MAX_CONTENT_LEN = 255;
    private static final int MAX_REMARK_LEN = 255;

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
        String rawType = form.getType() == null ? "" : form.getType().trim();
        String type;
        if (rawType.isEmpty() || "PERSONAL".equalsIgnoreCase(rawType)) {
            type = "PERSONAL";
        } else if ("COMPANY".equalsIgnoreCase(rawType)) {
            type = "COMPANY";
        } else {
            // 未知类型不能静默按个人开票，否则企业抬头会被开成个人票（税号同时丢失）
            throw new BizException("发票类型仅支持个人或企业");
        }
        String title = cleanText(form.getTitle(), "发票抬头", MAX_TITLE_LEN, true);
        String content = cleanText(form.getContent(), "发票内容", MAX_CONTENT_LEN, false);
        if (content.isEmpty()) {
            content = "生鲜商品";
        }
        String remark = cleanText(form.getRemark(), "备注", MAX_REMARK_LEN, false);
        String taxNo = "COMPANY".equals(type) ? normalizeTaxNo(form.getTaxNo()) : null;
        Invoice inv = new Invoice();
        inv.setOrderId(order.getId());
        inv.setOrderNo(order.getOrderNo());
        inv.setUserId(userId);
        inv.setMerchantId(order.getMerchantId());
        inv.setType(type);
        inv.setTitle(title);
        inv.setTaxNo(taxNo);
        inv.setContent(content);
        inv.setAmount(amount);
        inv.setStatus("APPLIED");
        inv.setRemark(remark.isEmpty() ? null : remark);
        inv.setApplyTime(LocalDateTime.now());
        invoiceMapper.insert(inv);
        // 站内信：通知平台管理员有新发票待开具（与 mock 实现同契约）
        List<User> admins = userMapper.selectList(new LambdaQueryWrapper<User>().eq(User::getRole, "ADMIN"));
        for (User admin : admins) {
            // bizNo 追加管理员 id：同一事件按收件人幂等，否则全局唯一键只放行第一个管理员
            notificationService.create(admin.getId(), "INVOICE", "新发票待开具",
                    String.format("用户「%s」申请开票 ¥%s（订单 %s），请及时处理", title, amount.toPlainString(), order.getOrderNo()),
                    "INV_APPLY:" + inv.getId() + ":" + admin.getId(), "/admin/finance");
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
            throw new BizException("该发票已作废，无法开具");
        }
        // 开具前再次确认订单仍处于可开票状态：红冲依赖各退款出口主动调用，
        // 这里做兜底，避免订单已取消却仍把票开出去（T14 二次核算的另一半）
        Order order = orderMapper.selectById(inv.getOrderId());
        if (order == null || !("PAID".equals(order.getStatus()) || "SHIPPED".equals(order.getStatus())
                || "DELIVERED".equals(order.getStatus()) || "COMPLETED".equals(order.getStatus()))) {
            throw new BizException("订单状态已变更，无法开具");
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
        // 同步内存对象：站内信/邮件必须用二次核算后的净额，而不是申请时的存档金额
        inv.setStatus("ISSUED");
        inv.setAmount(net);
        inv.setInvoiceNo(invoiceNo);
        inv.setIssueTime(LocalDateTime.now());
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
        boolean pending = "APPLIED".equals(inv.getStatus());
        if (!pending && !"ISSUED".equals(inv.getStatus())) {
            throw new BizException("该发票已作废，请勿重复操作");
        }
        String reasonText = cleanText(reason, "作废原因", MAX_REMARK_LEN, false);
        if (reasonText.isEmpty()) {
            reasonText = pending ? "申请已驳回" : "手工红冲";
        }
        int rows = invoiceMapper.update(null, new LambdaUpdateWrapper<Invoice>()
                .eq(Invoice::getId, invoiceId)
                .in(Invoice::getStatus, "APPLIED", "ISSUED")
                .set(Invoice::getStatus, "CANCELLED")
                .set(Invoice::getCancelTime, LocalDateTime.now())
                .set(Invoice::getRemark, reasonText));
        if (rows == 0) {
            throw new BizException("发票状态已变更，请刷新后重试");
        }
        if (pending) {
            // 待开票驳回：不产生红冲票，用户可修改抬头后立即重开（一单一票槽位已释放）
            notificationService.create(inv.getUserId(), "INVOICE", "发票申请已驳回",
                    String.format("订单 %s 的发票申请未通过：%s，可修改抬头后重新申请",
                            inv.getOrderNo(), reasonText),
                    "INV_REJECT:" + inv.getId(), "/invoices");
            mailToUser(inv.getUserId(), "【鲜达生鲜】电子发票申请未通过",
                    String.format("订单 %s 的发票申请未通过：%s。如需开票请在「我的发票」重新申请。",
                            inv.getOrderNo(), reasonText));
            return;
        }
        // 站内信：通知用户原票已红冲作废，可重新申请
        notificationService.create(inv.getUserId(), "INVOICE", "发票已作废",
                String.format("订单 %s 的发票（号码 %s）已红冲作废%s，如需开票请重新申请",
                        inv.getOrderNo(), inv.getInvoiceNo() == null ? "无" : inv.getInvoiceNo(),
                        "：" + reasonText),
                "INV_CANCEL:" + inv.getId(), "/invoices");
        mailToUser(inv.getUserId(), "【鲜达生鲜】电子发票已红冲 " + (inv.getInvoiceNo() == null ? "" : inv.getInvoiceNo()),
                String.format("订单 %s 的发票（号码 %s）已红冲作废：%s。如需开票请在「我的发票」重新申请。",
                        inv.getOrderNo(), inv.getInvoiceNo() == null ? "无" : inv.getInvoiceNo(),
                        reasonText));
    }

    /** 统一文本清洗：去首尾空白、限制长度、拒绝控制字符，错误信息带字段名 */
    private static String cleanText(String raw, String field, int maxLen, boolean required) {
        String s = raw == null ? "" : raw.trim();
        if (required && s.isEmpty()) {
            throw new BizException("请填写" + field);
        }
        if (s.length() > maxLen) {
            throw new BizException(field + "最多 " + maxLen + " 个字符");
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new BizException(field + "包含非法字符");
            }
        }
        return s;
    }

    /**
     * 纳税人识别号：15-20 位数字/大写字母；18 位统一社会信用代码不含 I/O/S/V/Z。
     * 个人抬头不走这里，税号一律置空。
     */
    private static String normalizeTaxNo(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase();
        if (s.isEmpty()) {
            throw new BizException("企业抬头必须填写纳税人识别号");
        }
        if (!s.matches("[0-9A-Z]{15,20}")) {
            throw new BizException("纳税人识别号应为 15-20 位数字或大写字母");
        }
        if (s.length() == 18 && s.matches(".*[IOSVZ].*")) {
            throw new BizException("纳税人识别号格式不正确（18 位统一社会信用代码不含 I/O/S/V/Z）");
        }
        return s;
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
