package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.PresaleActivity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PresaleActivityMapper extends BaseMapper<PresaleActivity> {

    /** 悲观行锁：在事务内锁定活动行，使「名额统计 + 扣减 + 写入」串行化，
     *  杜绝并发下限购校验被击穿（原非原子读后写在 20 并发下可超额成单）。 */
    @Select("SELECT * FROM presale_activity WHERE id = #{id} FOR UPDATE")
    PresaleActivity selectForUpdate(@Param("id") Long id);
}
