package com.fresh.dto;

import lombok.Data;

/**
 * 券模板失效删除结果：
 * 无领取记录直接物理删除（DELETED）；有领取记录时转作废（VOIDED），保留可追溯行。
 */
@Data
public class CouponTemplateDeleteVO {

    private Long templateId;

    /** DELETED-物理删除 VOIDED-转作废 */
    private String mode;

    /** 本次置为 VOID 的未使用券数量 */
    private int voidedCount;

    /** 保留的历史行数（已使用/已过期等非 UNUSED 行） */
    private int keptCount;
}
