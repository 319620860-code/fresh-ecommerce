package com.fresh.service;

import com.fresh.dto.CartItemVO;

import java.util.List;

/**
 * 购物车服务。
 */
public interface CartService {

    /** 当前用户购物车列表（含商品快照、折后价、小计） */
    List<CartItemVO> listByUser(Long userId);

    /** 加入购物车（已存在则合并数量，上限为库存） */
    void add(Long userId, Long productId, Integer quantity);

    /** 修改数量 / 勾选状态 */
    void update(Long userId, Long cartItemId, Integer quantity, Integer checked);

    /** 删除条目 */
    void remove(Long userId, Long cartItemId);
}
