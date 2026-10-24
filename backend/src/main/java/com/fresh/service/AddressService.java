package com.fresh.service;

import com.fresh.entity.Address;

import java.util.List;

/**
 * 收货地址服务。
 */
public interface AddressService {

    /** 当前用户地址列表（默认地址优先） */
    List<Address> listByUser(Long userId);

    /** 新增（首个地址自动设为默认） */
    Long add(Long userId, Address form);

    /** 修改 */
    void update(Long userId, Long addressId, Address form);

    /** 删除 */
    void remove(Long userId, Long addressId);

    /** 设为默认 */
    void setDefault(Long userId, Long addressId);
}
