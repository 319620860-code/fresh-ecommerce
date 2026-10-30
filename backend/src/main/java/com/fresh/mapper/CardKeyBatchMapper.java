package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.CardKeyBatch;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CardKeyBatchMapper extends BaseMapper<CardKeyBatch> {

    /**
     * 兑换时先锁批次行，把同一批次的并发兑换串行化
     * （与 CouponTemplateMapper.selectByIdForUpdate 同一手法：批次停用/有效期判定必须在锁内读）。
     */
    @Select("SELECT * FROM card_key_batch WHERE id = #{id} FOR UPDATE")
    CardKeyBatch selectByIdForUpdate(@Param("id") Long id);
}
