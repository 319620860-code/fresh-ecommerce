package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.entity.Address;
import com.fresh.service.AddressService;
import com.fresh.service.ColdChainZoneService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * 收货地址接口（需登录）。
 */
@RestController
@RequestMapping("/api/addresses")
public class AddressController {

    @Autowired
    private AddressService addressService;

    @Autowired
    private ColdChainZoneService coldChainZoneService;

    /** 冷链覆盖判定（只读）：前端据此显示是否在冷链配送范围内，不再让用户自己勾；
     *  省与市矛盾时直接判不覆盖（与镜像 GET /api/addresses/cold-chain 同口径） */
    @GetMapping("/cold-chain")
    public Result<ColdChainZoneService.Coverage> coldChain(@RequestParam(required = false) String province,
                                                      @RequestParam(required = false) String city,
                                                      @RequestParam(required = false) String district) {
        return Result.success(coldChainZoneService.evaluate(province, city, district));
    }

    /** 我的地址列表 */
    @GetMapping
    public Result<List<Address>> list() {
        return Result.success(addressService.listByUser(currentUserId()));
    }

    /** 新增地址 */
    @PostMapping
    public Result<Long> add(@RequestBody @Valid AddressForm form) {
        Address address = new Address();
        address.setReceiver(form.getReceiver());
        address.setPhone(form.getPhone());
        address.setProvince(form.getProvince());
        address.setCity(form.getCity());
        address.setDistrict(form.getDistrict());
        address.setDetail(form.getDetail());
        address.setIsDefault(form.getIsDefault());
        address.setLatitude(form.getLatitude());
        address.setLongitude(form.getLongitude());
        address.setUnlocatable(form.getUnlocatable() != null ? form.getUnlocatable() : 0);
        // 冷链覆盖由 service 按城市+区县判定，忽略 form.inColdZone
        return Result.success(addressService.add(currentUserId(), address));
    }

    /** 修改地址 */
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody @Valid AddressForm form) {
        Address address = new Address();
        address.setReceiver(form.getReceiver());
        address.setPhone(form.getPhone());
        address.setProvince(form.getProvince());
        address.setCity(form.getCity());
        address.setDistrict(form.getDistrict());
        address.setDetail(form.getDetail());
        address.setIsDefault(form.getIsDefault());
        address.setLatitude(form.getLatitude());
        address.setLongitude(form.getLongitude());
        address.setUnlocatable(form.getUnlocatable() != null ? form.getUnlocatable() : 0);
        addressService.update(currentUserId(), id, address);
        return Result.success();
    }

    /** 删除地址 */
    @DeleteMapping("/{id}")
    public Result<Void> remove(@PathVariable Long id) {
        addressService.remove(currentUserId(), id);
        return Result.success();
    }

    /** 设为默认地址 */
    @PutMapping("/{id}/default")
    public Result<Void> setDefault(@PathVariable Long id) {
        addressService.setDefault(currentUserId(), id);
        return Result.success();
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    @Data
    public static class AddressForm {
        @NotBlank(message = "请填写收货人")
        private String receiver;

        @NotBlank(message = "请填写收货电话")
        private String phone;

        private String province;

        private String city;

        private String district;

        @NotBlank(message = "请填写详细地址")
        private String detail;

        /** 是否冷链覆盖区域：1-是 0-否 */
        private Integer inColdZone;

        /** 是否默认地址：1-是 0-否 */
        private Integer isDefault;

        /** 纬度（选填）：缺省时该地址不参与就近派单与配送半径校验 */
        @DecimalMin(value = "-90", message = "纬度取值应在 -90 ~ 90")
        @DecimalMax(value = "90", message = "纬度取值应在 -90 ~ 90")
        private BigDecimal latitude;

        /** 经度（选填） */
        @DecimalMin(value = "-180", message = "经度取值应在 -180 ~ 180")
        @DecimalMax(value = "180", message = "经度取值应在 -180 ~ 180")
        private BigDecimal longitude;

        /** 是否无法定位·申请人工可配送豁免：1-是 0-否。勾选后允许在缺少坐标时保存，交由人工确认配送范围 */
        private Integer unlocatable;
    }
}
