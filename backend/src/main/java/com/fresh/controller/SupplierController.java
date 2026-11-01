package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.entity.Supplier;
import com.fresh.service.SupplierService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 供应商档案接口（进销存「进」环节）。
 */
@RestController
@RequestMapping("/api/merchant/suppliers")
@RequireRole(value = "MERCHANT", message = "仅商家可访问该模块")
public class SupplierController {

    @Autowired
    private SupplierService supplierService;

    @Autowired
    private com.fresh.service.StockAlertService stockAlertService;

    /**
     * 供应商履约评分表（损耗反哺上游）：退货率 + 过期未售率 → 评分/等级/是否需关注。
     * 字面量路径优先于 {@code /{id}} 匹配，不会被详情路由吃掉。
     */
    @GetMapping("/scorecard")
    public Result<List<com.fresh.algorithm.SupplierScore.Row>> scorecard() {
        return Result.success(stockAlertService.supplierScorecard(UserContext.getUserId()));
    }

    @GetMapping
    public Result<List<Supplier>> list() {
        return Result.success(supplierService.list(UserContext.getUserId()));
    }

    /** 服务端分页：keyword 模糊匹配名称/联系人 */
    @GetMapping("/page")
    public Result<Page<Supplier>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(supplierService.page(UserContext.getUserId(), keyword, page, size));
    }

    @PostMapping
    public Result<Supplier> create(@RequestBody @Valid SupplierForm form) {
        return Result.success(supplierService.create(UserContext.getUserId(), form.toEntity()));
    }

    @PutMapping("/{id}")
    public Result<Supplier> update(@PathVariable Long id, @RequestBody @Valid SupplierForm form) {
        return Result.success(supplierService.update(UserContext.getUserId(), id, form.toEntity()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        supplierService.delete(UserContext.getUserId(), id);
        return Result.success(null);
    }

    @Data
    public static class SupplierForm {
        @NotBlank(message = "供应商名称不能为空")
        private String name;
        private String contact;
        private String phone;
        /** 统一社会信用代码（18 位） */
        private String creditCode;
        /** 法定代表人 */
        private String legalRepresentative;
        /** 开户行 */
        private String bankName;
        /** 营业执照编号 */
        private String licenseNo;
        /** 营业执照有效期（空=长期有效） */
        private LocalDate licenseExpiry;
        /** 食品经营许可证编号 */
        private String foodLicenseNo;
        /** 食品经营许可证有效期（空=长期有效） */
        private LocalDate foodLicenseExpiry;
        private String remark;

        Supplier toEntity() {
            Supplier s = new Supplier();
            s.setName(name);
            s.setContact(contact);
            s.setPhone(phone);
            s.setCreditCode(creditCode);
            s.setLegalRepresentative(legalRepresentative);
            s.setBankName(bankName);
            s.setLicenseNo(licenseNo);
            s.setLicenseExpiry(licenseExpiry);
            s.setFoodLicenseNo(foodLicenseNo);
            s.setFoodLicenseExpiry(foodLicenseExpiry);
            s.setRemark(remark);
            return s;
        }
    }
}
