package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.CouponTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CouponTemplateMapper extends BaseMapper<CouponTemplate> {

    /**
     * 领取前锁定券模板行：同一模板的并发领取在此串行化，
     * 使「每人限领」「总量」校验与发券落在同一临界区内（原实现为 SELECT COUNT → INSERT 的 check-then-act，可被并发击穿）。
     */
    @Select("SELECT * FROM coupon_template WHERE id = #{id} FOR UPDATE")
    CouponTemplate selectByIdForUpdate(@Param("id") Long id);
}
