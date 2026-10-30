package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 惜食盲盒：商家把临期商品打包成固定低价出售（内容购买前隐藏） */
@Data
@TableName("blind_box")
public class BlindBox {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long merchantId;
    private String title;
    private String description;
    private BigDecimal price;
    private BigDecimal originalTotal;
    private Integer stock;
    private String coverImage;
    /** 1 在售 0 下架 */
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
