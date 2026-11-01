package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.Rider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RiderMapper extends BaseMapper<Rider> {

    /**
     * 派单前锁定骑手行：并单口径下「数在途单 → 判余量 → 占位」必须在同一临界区内完成，
     * 否则并发下单会一起通过余量校验、把该骑手压成超负荷（与券模板/卡密批次同一手法）。
     */
    @Select("SELECT * FROM rider WHERE id = #{id} FOR UPDATE")
    Rider selectByIdForUpdate(@Param("id") Long id);
}
