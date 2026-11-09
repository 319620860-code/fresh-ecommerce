package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 收货地址（含冷链配送区域标记）。
 */
@Data
@TableName("address")
public class Address {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户 user.id */
    private Long userId;

    /** 收货人 */
    private String receiver;

    /** 收货电话 */
    private String phone;

    /** 省 */
    private String province;

    /** 市 */
    private String city;

    /** 区/县 */
    private String district;

    /** 详细地址 */
    private String detail;

    /** 是否默认地址：1-是 0-否 */
    private Integer isDefault;

    /** 是否位于冷链配送覆盖区域：1-是 0-否 */
    private Integer inColdZone;

    /** 收货地址纬度（地理围栏/骑手调度用，论文 4.4） */
    private java.math.BigDecimal latitude;

    /** 收货地址经度 */
    private java.math.BigDecimal longitude;

    /** 是否无法定位·申请人工可配送豁免：1-是 0-否（硬卡定位要求时的兜底通道） */
    private Integer unlocatable;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
