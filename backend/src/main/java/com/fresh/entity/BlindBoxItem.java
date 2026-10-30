package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/** 惜食盲盒内含商品（购买后才在订单中可见） */
@Data
@TableName("blind_box_item")
public class BlindBoxItem {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long boxId;
    private Long productId;
    private String productName;
    private BigDecimal price;
    private Integer quantity;
}
