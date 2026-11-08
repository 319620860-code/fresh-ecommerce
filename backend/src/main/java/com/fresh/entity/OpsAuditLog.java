package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台操作审计：危险操作（改价、库存、订单强制取消、退款审核、优惠券、活动、商家审核、
 * 权限变更、数据导入导出）的统一留痕记录。
 *
 * <p>只追加不修改，回答「谁在什么时候、因为什么、把哪个对象从什么改成了什么」。</p>
 */
@Data
@TableName("ops_audit_log")
public class OpsAuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 操作场景/来源：MERCHANT_AUDIT、ACTIVITY_UPDATE、REFUND_AUDIT ... */
    private String scene;

    /** 操作对象：merchant#12、SECKILL#88、order#NO... */
    private String target;

    /** 操作前值 JSON 快照 */
    private String beforeValue;

    /** 操作后值 JSON 快照 */
    private String afterValue;

    /** 人类可读说明 */
    private String detail;

    /** 附加上下文 JSON */
    private String payload;

    /** 操作原因/备注 */
    private String reason;

    /** 操作人 user.id */
    private Long operatorId;

    /** 操作人展示名快照 */
    private String operatorName;

    /** 操作时间 */
    private LocalDateTime createdAt;
}
