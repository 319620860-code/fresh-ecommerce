package com.fresh.service;

import com.fresh.dto.PriceLogVO;
import com.fresh.entity.Product;
import com.fresh.entity.ProductPriceLog;

import java.math.BigDecimal;
import java.util.List;

/**
 * 价格变更审计 + 毛利护栏（P0-3）。
 *
 * <p>所有改价入口（商家后台手动改价、智能定价采纳）都经由此服务：先护栏、后落审计，
 * 审计写入与改价在同一事务内完成，避免「价格改了但没留痕」。</p>
 */
public interface ProductPriceAuditService {

    /** 毛利护栏结论（code=PRICE_BELOW_COST 已由服务层抛出业务异常，不会返回） */
    record PriceGuard(String code, String message) {
    }

    /**
     * 毛利护栏：新售价低于成本价时抛出 {@code BizException(PRICE_BELOW_COST)}；
     * 成本价 ≤ 新售价 < 成本×(1+margin_floor) 返回 MARGIN_BELOW_FLOOR 告警；否则返回 null。
     */
    PriceGuard guard(Product product, BigDecimal newPrice);

    /**
     * 写入一条改价审计（售价与划线价均未变化时不写，避免重复保存产生噪声）。
     *
     * @param product           已改价（或即将改价）的商品，用于取 productId / merchantId
     * @param oldPrice          变更前售价（DYNAMIC_PRICING 场景传变更前生效价）
     * @param newPrice          变更后售价（DYNAMIC_PRICING 场景传折后生效价）
     * @param oldOriginalPrice  变更前划线价
     * @param newOriginalPrice  变更后划线价
     * @param source            MANUAL / DYNAMIC_PRICING / SECKILL / BATCH_IMPORT
     * @param refId             来源业务单 id（如 discount_reminder.id），可为 null
     * @param operatorId        操作人 user.id
     * @return 写入的日志；未发生变化时返回 null
     */
    ProductPriceLog record(Product product, BigDecimal oldPrice, BigDecimal newPrice,
                           BigDecimal oldOriginalPrice, BigDecimal newOriginalPrice,
                           String source, Long refId, Long operatorId);

    /** 本店某商品的改价历史（按时间倒序，limit 上限 200）；严格校验商家归属 */
    List<PriceLogVO> list(Long userId, Long productId, int limit);

    /**
     * 平台管理端：任意商品的改价历史（不做商家归属隔离）。
     *
     * <p>按批次读取日志后，用商品「当前成本价」对每条新售价回算毛利护栏，
     * 命中时在 VO 上带 warningCode / warningMessage。成本价是当前值而非历史快照，
     * 因此告警码仅用于排查提示，不作为历史事实凭证。</p>
     */
    List<PriceLogVO> listForAdmin(Long productId, int limit);

    /**
     * 平台管理端：价格告警汇总。按商品取最近 20 条改价日志，用当前成本价回算护栏码，
     * 返回 {@code {total, byCode:[{code,count}]}}，供价格记录页的告警角标使用。
     */
    java.util.Map<String, Object> warnings();
}
