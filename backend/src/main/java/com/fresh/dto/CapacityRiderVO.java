package com.fresh.dto;

import lombok.Data;

/**
 * 运力补派候选骑手行（后台运力风险处置弹窗）。
 */
@Data
public class CapacityRiderVO {

    private Long id;
    private String name;
    private String phone;
    /** 并单上限 */
    private Integer maxLoad;
    /** 当前在手单数 */
    private Integer load;
    private Boolean online;
    private Boolean full;
    /** 可被选中派单：在线且未满载 */
    private Boolean selectable;
    /** 离线 / 满载 / 空闲 */
    private String statusText;
}
