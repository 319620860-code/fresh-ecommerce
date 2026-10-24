package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.User;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户 Mapper：继承 BaseMapper 即拥有单表 CRUD，
 * 复杂多表查询（如订单数据分析）在对应 Mapper 的 XML 中手写 SQL。
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {
}
