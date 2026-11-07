package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商家/店铺。
 */
@Data
@TableName("merchant")
public class Merchant {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关联 user.id（商家账号） */
    private Long userId;

    /** 店铺名称 */
    private String shopName;

    /** 店铺 Logo */
    private String logo;

    /** 店铺简介 */
    private String description;

    /** 联系人 */
    private String contactName;

    /** 联系电话 */
    private String contactPhone;

    /** 店铺地址 */
    private String address;

    /** 是否具备冷链资质：1-是 0-否 */
    private Integer coldChainCertified;

    /** 是否开通半小时达：1-是 0-否 */
    private Integer halfHourEnabled;

    /** 半小时达营业开始时间 */
    private java.time.LocalTime businessStart;

    /** 半小时达营业结束时间 */
    private java.time.LocalTime businessEnd;

    /** 门店纬度（地理围栏/骑手调度用，论文 4.4） */
    private java.math.BigDecimal latitude;

    /** 门店经度 */
    private java.math.BigDecimal longitude;

    /** 配送半径（km）：收货地址超出此半径则被地理围栏拦截（论文 4.4） */
    private java.math.BigDecimal deliveryRadiusKm;

    /** 配送运力渠道：SELF-自有运力(默认) PLATFORM-平台运力(达达模拟，自有调度降级为兜底) */
    private String deliveryChannel;

    /** 门店业态：SUPERMARKET-超市 LIFE-生活 */
    private String storeFormat;

    /** 线下营业开始（到店时段，与线上时段独立） */
    private java.time.LocalTime offlineStart;

    /** 线下营业结束（到店时段，与线上时段独立） */
    private java.time.LocalTime offlineEnd;

    /** 坐标状态：OK/SWAPPED/MISSING/OUT_OF_RANGE */
    private String coordStatus;

    /** 最近一次主数据质量校验时间 */
    private LocalDateTime dataCheckedAt;

    /** 审核状态：PENDING-待审核 APPROVED-通过 REJECTED-驳回 */
    private String auditStatus;

    /** 审核备注 */
    private String auditRemark;

    /** 可提现余额（P3-2：订单确认收货结算入账，退款冲回） */
    private java.math.BigDecimal balance;

    /** 提现审核中冻结额 */
    private java.math.BigDecimal frozenBalance;

    /** 提现收款支付宝账号（支付宝登录账号或 2088 用户 ID）；为空时提现走线下打款登记模式 */
    private String withdrawAccount;

    /** 提现收款账号最近变更时间（变更冷却期依据，防账号被改后立即提现） */
    private LocalDateTime withdrawAccountChangedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
