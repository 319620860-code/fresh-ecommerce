package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 供应商档案（进销存「进」环节），含资质信息与准入状态。
 */
@Data
@TableName("supplier")
public class Supplier {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 归属商家 merchant.id */
    private Long merchantId;

    /** 供应商名称 */
    private String name;

    /** 联系人 */
    private String contact;

    /** 联系电话 */
    private String phone;

    /** 统一社会信用代码（18 位） */
    private String creditCode;

    /** 法定代表人（主体一致性核验四要素之一） */
    private String legalRepresentative;

    /** 开户行（主体一致性核验四要素之一） */
    private String bankName;

    /** 营业执照编号 */
    private String licenseNo;

    /** 营业执照有效期（NULL 视为长期有效） */
    private LocalDate licenseExpiry;

    /** 食品经营许可证编号 */
    private String foodLicenseNo;

    /** 食品经营许可证有效期（NULL 视为长期有效） */
    private LocalDate foodLicenseExpiry;

    /** 资质状态：UNVERIFIED-待完善 VERIFIED-已核验 EXPIRED-已过期 */
    private String qualificationStatus;

    /** 备注（主营品类等） */
    private String remark;

    private LocalDateTime createdAt;
}
