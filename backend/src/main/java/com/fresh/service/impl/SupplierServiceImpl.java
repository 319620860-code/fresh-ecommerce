package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.SupplierQualification;
import com.fresh.entity.Merchant;
import com.fresh.entity.PurchaseOrder;
import com.fresh.entity.Supplier;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.PurchaseOrderMapper;
import com.fresh.mapper.SupplierMapper;
import com.fresh.service.SupplierService;
import com.fresh.task.SupplierQualificationTask;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;

@Service
public class SupplierServiceImpl implements SupplierService {

    private static final Pattern CREDIT_CODE = Pattern.compile("^[0-9A-Z]{18}$");

    @Autowired
    private SupplierMapper supplierMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private PurchaseOrderMapper purchaseOrderMapper;
    /** 资质复核逻辑（状态回写 + 到期提醒）：定时任务与商家录入/换证共用同一个判据 */
    @Autowired
    private SupplierQualificationTask qualificationTask;

    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用");
        }
        return m.getId();
    }

    @Override
    public List<Supplier> list(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        List<Supplier> list = supplierMapper.selectList(new LambdaQueryWrapper<Supplier>()
                .eq(Supplier::getMerchantId, merchantId)
                .orderByDesc(Supplier::getCreatedAt));
        // 资质状态按读取时刻重算：库里的快照依赖每日任务刷新，
        // 当天过期尚未跑到任务时会把过期供应商显示成「已核验」，前端也会据此放行选择。
        LocalDate today = LocalDate.now();
        list.forEach(s -> s.setQualificationStatus(SupplierQualification.statusOf(s, today)));
        return list;
    }

    @Override
    public Page<Supplier> page(Long userId, String keyword, long pageNo, long size) {
        Long merchantId = resolveMerchantId(userId);
        LambdaQueryWrapper<Supplier> w = new LambdaQueryWrapper<Supplier>()
                .eq(Supplier::getMerchantId, merchantId)
                .orderByDesc(Supplier::getCreatedAt);
        if (keyword != null && !keyword.isBlank()) {
            w.and(q -> q.like(Supplier::getName, keyword).or().like(Supplier::getContact, keyword));
        }
        Page<Supplier> result = supplierMapper.selectPage(new Page<>(pageNo, size), w);
        LocalDate today = LocalDate.now();
        result.getRecords().forEach(s -> s.setQualificationStatus(SupplierQualification.statusOf(s, today)));
        return result;
    }

    @Override
    public Supplier create(Long userId, Supplier input) {
        Long merchantId = resolveMerchantId(userId);
        Supplier s = new Supplier();
        s.setMerchantId(merchantId);
        applyQualification(s, input);
        checkDuplicateName(merchantId, s.getName(), null);
        s.setQualificationStatus(SupplierQualification.statusOf(s, LocalDate.now()));
        supplierMapper.insert(s);
        qualificationTask.checkOne(s, LocalDate.now());
        return s;
    }

    @Override
    public Supplier update(Long userId, Long id, Supplier input) {
        Long merchantId = resolveMerchantId(userId);
        Supplier s = supplierMapper.selectById(id);
        if (s == null || !s.getMerchantId().equals(merchantId)) {
            throw new BizException("供应商不存在");
        }
        applyQualification(s, input);
        checkDuplicateName(merchantId, s.getName(), id);
        s.setQualificationStatus(SupplierQualification.statusOf(s, LocalDate.now()));
        supplierMapper.updateById(s);
        qualificationTask.checkOne(s, LocalDate.now());
        return s;
    }

    /** 名称/联系方式/资质字段统一写入与校验 */
    private void applyQualification(Supplier target, Supplier input) {
        String name = trim(input.getName());
        if (!StringUtils.hasText(name)) {
            throw new BizException("供应商名称不能为空");
        }
        String creditCode = trim(input.getCreditCode());
        if (StringUtils.hasText(creditCode) && !CREDIT_CODE.matcher(creditCode).matches()) {
            throw new BizException("统一社会信用代码应为 18 位数字或大写字母");
        }
        target.setName(name);
        target.setContact(trim(input.getContact()));
        target.setPhone(trim(input.getPhone()));
        target.setCreditCode(creditCode);
        target.setLegalRepresentative(trim(input.getLegalRepresentative()));
        target.setBankName(trim(input.getBankName()));
        target.setLicenseNo(trim(input.getLicenseNo()));
        target.setLicenseExpiry(input.getLicenseExpiry());
        target.setFoodLicenseNo(trim(input.getFoodLicenseNo()));
        target.setFoodLicenseExpiry(input.getFoodLicenseExpiry());
        target.setRemark(trim(input.getRemark()));
    }

    private String trim(String v) {
        return v == null ? null : v.trim();
    }

    @Override
    public void delete(Long userId, Long id) {
        Long merchantId = resolveMerchantId(userId);
        Supplier s = supplierMapper.selectById(id);
        if (s == null || !s.getMerchantId().equals(merchantId)) {
            throw new BizException("供应商不存在");
        }
        // 引用检查：被采购单引用（含历史记录）时不允许删除，避免 supplier_id 悬挂与统计失真
        Long refs = purchaseOrderMapper.selectCount(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                .eq(PurchaseOrder::getSupplierId, id));
        if (refs != null && refs > 0) {
            throw new BizException("该供应商已有 " + refs + " 条采购记录，无法删除（可停用或改名归档）");
        }
        supplierMapper.deleteById(id);
    }

    /** 同商家下供应商名称唯一校验（排除自身 id） */
    private void checkDuplicateName(Long merchantId, String name, Long excludeId) {
        LambdaQueryWrapper<Supplier> w = new LambdaQueryWrapper<Supplier>()
                .eq(Supplier::getMerchantId, merchantId)
                .eq(Supplier::getName, name);
        if (excludeId != null) {
            w.ne(Supplier::getId, excludeId);
        }
        if (supplierMapper.selectCount(w) > 0) {
            throw new BizException("该商家下已存在同名供应商「" + name + "」");
        }
    }
}
