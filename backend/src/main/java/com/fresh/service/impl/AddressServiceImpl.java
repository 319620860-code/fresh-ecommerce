package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.RegionConsistency;
import com.fresh.entity.Address;
import com.fresh.entity.Order;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.OrderMapper;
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
    private OrderMapper orderMapper;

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
        address.setIsDefault(first || Integer.valueOf(1).equals(form.getIsDefault()) ? 1 : 0);
        address.setLatitude(form.getLatitude());
        address.setLongitude(form.getLongitude());
        address.setUnlocatable(form.getUnlocatable() != null ? form.getUnlocatable() : 0);
        fillMissingGeo(address);
        enforceLocatable(address);
        // 冷链覆盖由系统判定：按高德校准 + 行政区划兜底后的城市/区县重算，忽略表单里的 inColdZone
        address.setInColdZone(coldChainZoneService.evaluate(address.getCity(), address.getDistrict()).covered() ? 1 : 0);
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
        // 坐标按「传了才改」处理：地址编辑表单不带经纬度时，不能把已有坐标抹成 NULL，
        // 否则该地址会静默失去就近派单与配送半径校验能力
        if (form.getLatitude() != null) {
            exist.setLatitude(form.getLatitude());
        }
        if (form.getLongitude() != null) {
            exist.setLongitude(form.getLongitude());
        }
        exist.setUnlocatable(form.getUnlocatable() != null ? form.getUnlocatable() : 0);
        fillMissingGeo(exist);
        enforceLocatable(exist);
        // 同上：冷链覆盖跟着校准后的城市/区县走，不接受调用方直接改 inColdZone
        exist.setInColdZone(coldChainZoneService.evaluate(exist.getCity(), exist.getDistrict()).covered() ? 1 : 0);
        // 默认标记只在调用方显式给出 isDefault 时才改动：
        // 编辑表单通常只提交地址字段，缺失（null）不等于“取消默认”，否则改个电话就会把默认地址清空
        Integer wantDefault = form.getIsDefault();
        if (Integer.valueOf(1).equals(wantDefault)) {
            exist.setIsDefault(1);
        } else if (Integer.valueOf(0).equals(wantDefault) && Integer.valueOf(1).equals(exist.getIsDefault())) {
            // 取消默认地址：仅当还存在其他地址时才允许，保证用户至少有一个默认地址
            // （否则秒杀/预售/下单的"默认地址"解析会落空）
            long others = addressMapper.selectCount(new LambdaQueryWrapper<Address>()
                    .eq(Address::getUserId, userId).ne(Address::getId, addressId));
            if (others <= 0) {
                throw new BizException("至少需要保留一个默认地址");
            }
            exist.setIsDefault(0);
        }
        addressMapper.updateById(exist);
        if (Integer.valueOf(1).equals(exist.getIsDefault())) {
            clearOtherDefault(userId, addressId);
        }
    }

    @Override
    @Transactional
    public void remove(Long userId, Long addressId) {
        Address exist = getOwned(userId, addressId);
        // 在途订单仍要用该地址做派单/ETA/支付回调校验；删掉会让订单失去坐标而无法重新派单
        long activeOrders = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getAddressId, addressId)
                .in(Order::getStatus, "CREATED", "PAID", "SHIPPED"));
        if (activeOrders > 0) {
            throw new BizException("该地址有未完成的订单，暂不能删除");
        }
        boolean wasDefault = Integer.valueOf(1).equals(exist.getIsDefault());
        addressMapper.deleteById(addressId);
        // 删除默认地址后必须有人接替，否则用户"有地址但没有默认地址"
        if (wasDefault) {
            Address next = addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                    .eq(Address::getUserId, userId)
                    .orderByDesc(Address::getUpdatedAt)
                    .last("limit 1"));
            if (next != null) {
                addressMapper.update(null, new LambdaUpdateWrapper<Address>()
                        .eq(Address::getId, next.getId())
                        .set(Address::getIsDefault, 1));
            }
        }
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
        // 行政区划一致性兜底：先按城市反查纠正省份，高德失败/检索串矛盾也不会原样落库
        reconcileProvince(address);
        // 省与市矛盾时不把错省拼进检索串，避免高德检索自相矛盾串直接失败
        String province = RegionConsistency.conflict(address.getProvince(), address.getCity())
                ? "" : nullToEmpty(address.getProvince());
        String text = new StringBuilder()
                .append(province)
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
        // 高德未返回省份时仍按城市兜底纠正，保证省市区三者不矛盾（与镜像 reconcileRegion 同口径）
        reconcileProvince(address);
    }

    /** 按城市反查所属省级行政区纠正 province；未收录城市不改写（与镜像 CITY_PROVINCE 表一致） */
    private static void reconcileProvince(Address address) {
        String expected = RegionConsistency.provinceOf(address.getCity());
        if (expected == null) {
            return;
        }
        String current = address.getProvince();
        if (current != null && RegionConsistency.stripRegion(expected).equals(RegionConsistency.stripRegion(current))) {
            return;
        }
        address.setProvince(expected);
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

    /**
     * 定位硬卡：保存前必须已获得经纬度（前端点「根据地址自动定位」或后端按文本地理编码成功）。
     * 两者皆空说明该地址高德无法解析，属不可达/虚假地址，不允许直接落库；
     * 仅当显式勾选「无法定位·申请人工豁免」(unlocatable=1) 时放行，交由人工确认配送范围。
     */
    private void enforceLocatable(Address address) {
        boolean located = address.getLatitude() != null && address.getLongitude() != null;
        boolean exempt = Integer.valueOf(1).equals(address.getUnlocatable());
        if (!located && !exempt) {
            throw new BizException("收货地址无法定位：请检查省/市/区与详细地址是否正确，或先点「根据地址自动定位」获取坐标；"
                    + "若该区域高德暂无法解析，可勾选「无法定位·申请人工豁免」由人工确认可配送范围");
        }
    }
}
