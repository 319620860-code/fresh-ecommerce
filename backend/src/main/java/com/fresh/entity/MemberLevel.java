package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会员等级（折扣率 + 积分倍率）。
 */
@Data
@TableName("member_level")
public class MemberLevel {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 等级序号：1-普通 2-银卡 3-金卡 */
    private Integer level;

    /** 等级名称 */
    private String name;

    /** 升级所需成长值下限 */
    private Integer growthMin;

    /** 会员折扣率：1.00=无折扣 0.95=95 折 */
    private BigDecimal discountRate;

    /** 积分倍率：1 元消费所得积分（金卡可 > 1） */
    private BigDecimal pointsRate;

    private LocalDateTime createdAt;
}
