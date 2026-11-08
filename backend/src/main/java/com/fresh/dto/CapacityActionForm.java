package com.fresh.dto;

import lombok.Data;

/**
 * 运力风险处置请求：联系商家用 note，标记处理用 remark。
 */
@Data
public class CapacityActionForm {

    private String note;
    private String remark;
}
