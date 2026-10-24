package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商品分类（支持两级：parent_id=0 为一级分类）。
 */
@Data
@TableName("category")
public class Category {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 分类名称 */
    private String name;

    /** 父分类 ID，0 表示一级分类 */
    private Long parentId;

    /** 分类图标 */
    private String icon;

    /** 排序，越小越靠前 */
    private Integer sort;

    private LocalDateTime createdAt;
}
