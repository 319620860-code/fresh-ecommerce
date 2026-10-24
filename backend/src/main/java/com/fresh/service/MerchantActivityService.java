package com.fresh.service;

import com.fresh.dto.ActivityForm;
import com.fresh.dto.MerchantActivityVO;

import java.util.List;

/**
 * 商家活动管理（增删改 + 查询），作用于 seckill_activity / presale_activity，
 * 与原只读的 SeckillController / PresaleController 互补，不影响前台展示逻辑。
 */
public interface MerchantActivityService {

    /** 本店活动列表（秒杀 + 预售，按开始时间倒序） */
    List<MerchantActivityVO> list(Long userId);

    /** 新建活动（采纳推荐或手动新建） */
    MerchantActivityVO create(Long userId, ActivityForm form);

    /** 编辑活动（改价 / 库存 / 排期） */
    MerchantActivityVO update(Long userId, Long id, ActivityForm form);

    /** 停用活动（软删除，保留记录） */
    void remove(Long userId, Long id, String type);
}
