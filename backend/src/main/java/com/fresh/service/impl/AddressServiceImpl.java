package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.Address;
import com.fresh.mapper.AddressMapper;
import com.fresh.service.AddressService;
import com.fresh.service.AmapWebService;
import com.fresh.service.ColdChainZoneService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Service
public class AddressServiceImpl implements AddressService {

    @Autowired
    private AddressMapper addressMapper;

    @Autowired
    private AmapWebService amapWebService;

    @Autowired
    private ColdChainZoneService coldChainZoneService;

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
        // 冷链覆盖由系统判定，忽略表单里的 inColdZone
        address.setInColdZone(coldChainZoneService.evaluate(form.getCity(), form.getDistrict()).covered() ? 1 : 0);
        address.setIsDefault(first || Integer.valueOf(1).equals(form.getIsDefault()) ? 1 : 0);
        address.setLatitude(form.getLatitude());
        address.setLongitude(form.getLongitude());
        fillMissingGeo(address);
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
        // 同上：冷链覆盖跟着城市/区县走，不接受调用方直接改 inColdZone
        exist.setInColdZone(coldChainZoneService.evaluate(exist.getCity(), exist.getDistrict()).covered() ? 1 : 0);
        // 坐标按「传了才改」处理：地址编辑表单不带经纬度时，不能把已有坐标抹成 NULL，
        // 否则该地址会静默失去就近派单与配送半径校验能力
        if (form.getLatitude() != null) {
            exist.setLatitude(form.getLatitude());
        }
        if (form.getLongitude() != null) {
            exist.setLongitude(form.getLongitude());
        }
        fillMissingGeo(exist);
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

    /**
     * 地址未带坐标时用高德地理编码补齐；失败静默跳过（不阻断地址保存），
     * 后续仍可手动填经纬度或由前端“自动定位”重试。
     */
    private void fillMissingGeo(Address address) {
        String text = new StringBuilder()
                .append(nullToEmpty(address.getProvince()))
                .append(nullToEmpty(address.getCity()))
                .append(nullToEmpty(address.getDistrict()))
                .append(nullToEmpty(address.getDetail()))
                .toString();
        if (!StringUtils.hasText(text)) {
            return;
        }
        AmapWebService.GeoPoint point = amapWebService.geocode(text);
        if (point == null) {
            return;
        }
        if (address.getLatitude() == null && address.getLongitude() == null && point.hasCoordinate()) {
            address.setLatitude(BigDecimal.valueOf(point.latitude()).setScale(6, RoundingMode.HALF_UP));
            address.setLongitude(BigDecimal.valueOf(point.longitude()).setScale(6, RoundingMode.HALF_UP));
        }
        calibrateRegion(address, point);
    }

    /**
     * 用高德结构化行政区校准省/市/区：用户手填「武侯」→ 权威的「武侯区」。
     * 冷链覆盖判定吃的是区县字符串，校准后不再依赖别名表兜底。
     */
    private void calibrateRegion(Address address, AmapWebService.GeoPoint point) {
        String province = point.province();
        String city = point.city();
        String district = point.district();
        if (StringUtils.hasText(province) && !normalize(province).equals(normalize(address.getProvince()))) {
            address.setProvince(province);
        }
        if (StringUtils.hasText(city) && !normalize(city).equals(normalize(address.getCity()))) {
            address.setCity(city);
        }
        if (StringUtils.hasText(district) && !normalize(district).equals(normalize(address.getDistrict()))) {
            address.setDistrict(district);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value.trim();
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
