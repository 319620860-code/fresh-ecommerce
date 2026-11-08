package com.fresh.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.entity.StockLog;

/**
 * 库存流水服务：记录每一次库存变动，支持商家按商品/类型分页查询。
 */
public interface StockLogService {

    /**
     * 记一条库存流水。调用方应在库存 update 之后调用：
     * 内部以当前数据库库存作为 after_stock，反推 before_stock = after - changeQty。
     *
     * @param productId  商品 id
     * @param changeQty  变动数量（正=入库，负=出库）
     * @param bizType    业务类型（ORDER_RESERVE/ORDER_CANCEL/PURCHASE_IN/MANUAL/DAMAGE/EXPIRE）
     * @param bizNo      业务单号（可空）
     * @param remark     备注（可空）
     * @param operatorId 操作人 user.id（可空，如系统任务）
     */
    default void record(Long productId, int changeQty, String bizType, String bizNo,
                        String remark, Long operatorId) {
        record(productId, changeQty, bizType, bizNo, remark, operatorId, null);
    }

    /** 记一条带批次归属与报损原因码的库存流水（人工报损入口用） */
    void record(Long productId, int changeQty, String bizType, String bizNo,
                String remark, Long operatorId, Long batchId, String reasonCode);

    /** 记一条带批次归属的库存流水（入库/损耗/报废等可定位到单一批次的场景） */
    default void record(Long productId, int changeQty, String bizType, String bizNo,
                        String remark, Long operatorId, Long batchId) {
        record(productId, changeQty, bizType, bizNo, remark, operatorId, batchId, null);
    }

    /**
     * 登记损耗出库 / 过期报废（生鲜损耗治理的人工登记入口）：
     * 校验库存充足 → 原子扣减（乐观锁）→ 负向记账（biz_type=DAMAGE/EXPIRE）→ 立即复查该商品预警。
     *
     * @param lossType DAMAGE-损耗出库（破损/变质等） EXPIRE-过期报废
     */
    void recordLoss(Long userId, Long productId, Integer quantity, String lossType, String reason);

    /**
     * 同上，并落报损原因码（INCOMING_QUALITY/STORAGE/SLOW_SHELF/OVER_ORDER/CUSTOMER）。
     * 原因码非法时直接拒绝，避免结构化又退化成自由文本。
     */
    void recordLoss(Long userId, Long productId, Integer quantity, String lossType, String reason,
                    String reasonCode);

    /**
     * 损耗结构表（归因驱动改进）：按报损原因聚合数量与货值，给出占比最高者及其改进动作，
     * 并列出损耗 Top5 商品。未标注原因的历史流水单列一档，不混进五类。
     */
    com.fresh.algorithm.LossReasons.Structure lossStructure(Long userId, Integer days);

    /**
     * 损耗机制指标（临期去化率 / 到期报废率）。
     * 只算不需要反事实的可观测口径；「提升度」需要对照组，单店流水给不出，故不提供。
     */
    com.fresh.algorithm.LossMetrics.Summary lossMetrics(Long userId, Integer days);

    /** 商家分页查询本店库存流水 */
    IPage<StockLog> pageByMerchant(Long userId, Long productId, String bizType, int page, int size);

    /** 平台管理端：按商品分页查询库存流水（不限商家归属），created_at 倒序 */
    IPage<StockLog> pageByProduct(Long productId, String bizType, int page, int size);

    /**
     * 商家库存健康度：把「损耗率」与「缺货风险」两个方向失衡放在一起看，
     * 用于回答生鲜经营的核心矛盾——备货多了损耗、备货少了缺货。
     */
    com.fresh.dto.StockHealthVO health(Long userId);
}
