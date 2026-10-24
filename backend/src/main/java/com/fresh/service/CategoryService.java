package com.fresh.service;

import com.fresh.dto.CategoryVO;

import java.util.List;

/**
 * 分类服务：返回两级分类树。
 */
public interface CategoryService {

    /** 分类树（一级分类含子分类） */
    List<CategoryVO> tree();
}
