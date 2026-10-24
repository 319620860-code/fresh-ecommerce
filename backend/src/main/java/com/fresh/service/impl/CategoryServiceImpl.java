package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.SimpleCache;
import com.fresh.dto.CategoryVO;
import com.fresh.entity.Category;
import com.fresh.mapper.CategoryMapper;
import com.fresh.service.CategoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class CategoryServiceImpl implements CategoryService {

    /** 分类树缓存 key（分类极少变动，缓存 5 分钟） */
    private static final String TREE_CACHE_KEY = "category:tree";

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private SimpleCache cache;

    @Override
    public List<CategoryVO> tree() {
        // 分类树是典型的读多写少热点数据：进程内缓存 5 分钟
        return cache.get(TREE_CACHE_KEY, 300_000L, this::loadTree);
    }

    private List<CategoryVO> loadTree() {
        List<Category> all = categoryMapper.selectList(
                new LambdaQueryWrapper<Category>().orderByAsc(Category::getSort));

        // 按父 ID 分组
        Map<Long, List<Category>> byParent = all.stream()
                .collect(Collectors.groupingBy(Category::getParentId));

        // 一级分类（parentId=0），各自挂上子分类
        return byParent.getOrDefault(0L, List.of()).stream().map(parent -> {
            CategoryVO vo = toVO(parent);
            List<Category> children = byParent.getOrDefault(parent.getId(), List.of());
            vo.setChildren(children.stream().map(this::toVO).toList());
            return vo;
        }).toList();
    }

    private CategoryVO toVO(Category c) {
        CategoryVO vo = new CategoryVO();
        vo.setId(c.getId());
        vo.setName(c.getName());
        vo.setIcon(c.getIcon());
        vo.setSort(c.getSort());
        return vo;
    }
}
