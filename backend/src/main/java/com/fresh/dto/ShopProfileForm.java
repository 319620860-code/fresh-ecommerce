package com.fresh.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/** 商家提交的店铺资料表单；冷链资质与审核状态不在可编辑范围内 */
@Data
public class ShopProfileForm {
    @NotBlank(message = "请填写店铺名称")
    @Size(min = 2, max = 40, message = "店铺名称需为 2-40 个字符")
    private String shopName;

    @Size(max = 200, message = "店铺简介不超过 200 字")
    private String description;

    private String contactName;

    private String contactPhone;

    @NotBlank(message = "请填写门店地址")
    @Size(min = 4, max = 120, message = "门店地址需为 4-120 个字符")
    private String address;

    private BigDecimal latitude;

    private BigDecimal longitude;

    /** 配送半径（公里）1-50 */
    private BigDecimal deliveryRadiusKm;

    /** 门店业态：SUPERMARKET-超市 LIFE-生活 */
    private String storeFormat;

    /** 线下营业时段（到店时段，与线上时段独立） */
    private java.time.LocalTime offlineStart;

    private java.time.LocalTime offlineEnd;
}
