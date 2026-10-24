package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 分类树 VO：一级分类 + 子分类列表。
 */
@Data
public class CategoryVO {

    private Long id;

    private String name;

    private String icon;

    private Integer sort;

    /** 子分类（一级分类才有） */
    private List<CategoryVO> children;
}
