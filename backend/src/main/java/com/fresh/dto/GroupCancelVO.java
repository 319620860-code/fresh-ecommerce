package com.fresh.dto;

import lombok.Data;

/**
 * 取消整单（跨店合单待支付）的结果。
 *
 * <p>首次取消返回 alreadyClosed=false；重复取消（组已 CLOSED，含超时任务关单）返回
 * alreadyClosed=true 并带可读文案，前端据此提示「该账单已取消」。两种情况业务码都是 200，
 * 且重复取消不做任何资产回补，保持原有的幂等语义。</p>
 */
@Data
public class GroupCancelVO {

    /** 组号 */
    private String groupNo;

    /** 本次调用前账单是否已关闭（true=重复取消，未做任何变更） */
    private Boolean alreadyClosed;

    /** 面向用户的提示文案 */
    private String message;

    public static GroupCancelVO cancelled(String groupNo) {
        GroupCancelVO vo = new GroupCancelVO();
        vo.setGroupNo(groupNo);
        vo.setAlreadyClosed(false);
        vo.setMessage("整单已取消，库存与优惠已退回");
        return vo;
    }

    public static GroupCancelVO alreadyClosed(String groupNo) {
        GroupCancelVO vo = new GroupCancelVO();
        vo.setGroupNo(groupNo);
        vo.setAlreadyClosed(true);
        vo.setMessage("该账单已取消，无需重复操作");
        return vo;
    }
}
