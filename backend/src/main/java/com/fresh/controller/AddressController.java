package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.entity.Address;
import com.fresh.service.AddressService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 收货地址接口（需登录）。
 */
@RestController
@RequestMapping("/api/addresses")
public class AddressController {

    @Autowired
    private AddressService addressService;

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
        address.setInColdZone(form.getInColdZone());
        address.setIsDefault(form.getIsDefault());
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
        address.setInColdZone(form.getInColdZone());
        address.setIsDefault(form.getIsDefault());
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
    }
}
