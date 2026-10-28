package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.Address;
import com.fresh.mapper.AddressMapper;
import com.fresh.service.AddressService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
public class AddressServiceImpl implements AddressService {

    @Autowired
    private AddressMapper addressMapper;

    @Override
    public List<Address> listByUser(Long userId) {
        return addressMapper.selectList(new LambdaQueryWrapper<Address>()
                .eq(Address::getUserId, userId)
                .orderByDesc(Address::getIsDefault)
                .orderByDesc(Address::getUpdatedAt));
    }

    @Override
    @Transactional
    public Long add(Long userId, Address form) {
        validate(form);
        boolean first = addressMapper.selectCount(
                new LambdaQueryWrapper<Address>().eq(Address::getUserId, userId)) == 0;
        Address address = new Address();
        address.setUserId(userId);
        address.setReceiver(form.getReceiver());
        address.setPhone(form.getPhone());
        address.setProvince(form.getProvince());
        address.setCity(form.getCity());
        address.setDistrict(form.getDistrict());
        address.setDetail(form.getDetail());
        address.setInColdZone(form.getInColdZone() == null ? 0 : form.getInColdZone());
        address.setIsDefault(first || Integer.valueOf(1).equals(form.getIsDefault()) ? 1 : 0);
        address.setLatitude(form.getLatitude());
        address.setLongitude(form.getLongitude());
        addressMapper.insert(address);
        if (Integer.valueOf(1).equals(address.getIsDefault())) {
            clearOtherDefault(userId, address.getId());
        }
        return address.getId();
    }

    @Override
    @Transactional
    public void update(Long userId, Long addressId, Address form) {
        Address exist = getOwned(userId, addressId);
        validate(form);
        exist.setReceiver(form.getReceiver());
        exist.setPhone(form.getPhone());
        exist.setProvince(form.getProvince());
        exist.setCity(form.getCity());
        exist.setDistrict(form.getDistrict());
        exist.setDetail(form.getDetail());
        if (form.getInColdZone() != null) {
            exist.setInColdZone(form.getInColdZone());
        }
        // 坐标按「传了才改」处理：地址编辑表单不带经纬度时，不能把已有坐标抹成 NULL，
        // 否则该地址会静默失去就近派单与配送半径校验能力
        if (form.getLatitude() != null) {
            exist.setLatitude(form.getLatitude());
        }
        if (form.getLongitude() != null) {
            exist.setLongitude(form.getLongitude());
        }
        addressMapper.updateById(exist);
        if (Integer.valueOf(1).equals(form.getIsDefault())) {
            exist.setIsDefault(1);
            addressMapper.updateById(exist);
            clearOtherDefault(userId, addressId);
        } else if (Integer.valueOf(1).equals(exist.getIsDefault())) {
            // 取消默认地址：仅当还存在其他地址时才允许，保证用户至少有一个默认地址
            // （否则秒杀/预售/下单的"默认地址"解析会落空）
            long others = addressMapper.selectCount(new LambdaQueryWrapper<Address>()
                    .eq(Address::getUserId, userId).ne(Address::getId, addressId));
            if (others > 0) {
                exist.setIsDefault(0);
                addressMapper.updateById(exist);
            }
        }
    }

    @Override
    public void remove(Long userId, Long addressId) {
        getOwned(userId, addressId);
        addressMapper.deleteById(addressId);
    }

    @Override
    @Transactional
    public void setDefault(Long userId, Long addressId) {
        getOwned(userId, addressId);
        addressMapper.update(null, new LambdaUpdateWrapper<Address>()
                .eq(Address::getId, addressId)
                .set(Address::getIsDefault, 1));
        clearOtherDefault(userId, addressId);
    }

    private Address getOwned(Long userId, Long addressId) {
        Address address = addressMapper.selectById(addressId);
        if (address == null || !address.getUserId().equals(userId)) {
            throw new BizException("地址不存在");
        }
        return address;
    }

    private void clearOtherDefault(Long userId, Long keepId) {
        addressMapper.update(null, new LambdaUpdateWrapper<Address>()
                .eq(Address::getUserId, userId)
                .ne(Address::getId, keepId)
                .set(Address::getIsDefault, 0));
    }

    private void validate(Address form) {
        if (!StringUtils.hasText(form.getReceiver())) {
            throw new BizException("请填写收货人");
        }
        if (!StringUtils.hasText(form.getPhone())) {
            throw new BizException("请填写收货电话");
        }
        if (!StringUtils.hasText(form.getDetail())) {
            throw new BizException("请填写详细地址");
        }
    }
}
