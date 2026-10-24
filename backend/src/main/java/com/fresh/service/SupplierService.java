package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.entity.Supplier;

import java.util.List;

/**
 * 供应商档案服务（进销存「进」环节）。
 */
public interface SupplierService {

    List<Supplier> list(Long userId);

    /** 服务端分页（P2-10）：keyword 模糊匹配名称/联系人 */
    Page<Supplier> page(Long userId, String keyword, long pageNo, long size);

    Supplier create(Long userId, Supplier input);

    Supplier update(Long userId, Long id, Supplier input);

    void delete(Long userId, Long id);
}
