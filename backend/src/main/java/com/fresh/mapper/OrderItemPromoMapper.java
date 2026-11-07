package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.OrderItemPromo;
import org.apache.ibatis.annotations.Mapper;

/** 订单行逐项优惠归属明细（P3-C3）。 */
@Mapper
public interface OrderItemPromoMapper extends BaseMapper<OrderItemPromo> {
}
