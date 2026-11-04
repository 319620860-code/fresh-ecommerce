package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.CreateOrderForm;
import com.fresh.dto.DispatchMapVO;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;

import java.time.LocalDate;
import java.util.List;

/**
 * 订单服务：下单（购物车结算/直接购买）、查询、取消、确认收货。
 */
public interface OrderService {

    /** 创建订单（事务：订单 + 明细 + 清理购物车） */
    OrderVO create(Long userId, CreateOrderForm form);

    /**
     * 以指定成交价创建订单（供秒杀等特殊场景复用）。
     * 调用方自行保证 lines 中的 price 合法（如秒杀价）。
     */
    OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark);

    /**
     * 以指定成交价 + 订单类型创建订单（秒杀/预售复用）。
     *
     * @param orderType           NORMAL/SECKILL/PRESALE
     * @param expectedDeliveryTime 预计发货时间（预售单）
     */
    OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                            String orderType, java.time.LocalDateTime expectedDeliveryTime);

    /**
     * 以指定成交价 + 订单类型 + 用户期望配送时间创建订单（普通下单复用，含配送时段）。
     *
     * @param orderType           NORMAL/SECKILL/PRESALE
     * @param expectedDeliveryTime 预计发货时间（预售单）
     * @param deliveryDate        期望配送日期（null=尽快送达）
     * @param deliverySlot        期望配送时段（null=不限）
     */
    OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                            String orderType, java.time.LocalDateTime expectedDeliveryTime,
                            java.time.LocalDate deliveryDate, String deliverySlot);

    /**
     * 含优惠的完整下单入口（普通下单复用）：支持会员价 / 优惠券 / 积分抵扣。
     *
     * @param userCouponId 选中的用户券（null=不使用）
     * @param usePoints    是否使用积分抵扣
     */
    OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                            String orderType, java.time.LocalDateTime expectedDeliveryTime,
                            java.time.LocalDate deliveryDate, String deliverySlot,
                            List<Long> couponIds, Boolean usePoints);

    /** 我的订单分页（可按状态过滤） */
    Page<OrderVO> pageByUser(Long userId, String status, String orderNo, long page, long size);

    /** 订单详情 */
    OrderVO detailByOrderNo(Long userId, String orderNo);

    /**
     * 取消订单：
     * - 待支付（CREATED）：原子取消，回补库存/释放名额/退还券与积分；
     * - 已支付未发货（PAID 且未拣货未发货，P1-3）：取消即原路退款，
     *   复用退款执行核心原子回退支付单/库存/券/积分/销量。
     */
    void cancel(Long userId, String orderNo, String reason);

    /**
     * 系统取消（订单超时未支付自动取消等场景）：无用户归属校验。
     * 与用户取消共用同一套原子取消逻辑（CAS 抢占状态 → 支付单置失败 → 回补库存 → 释放名额），
     * 保证两条路径行为一致且并发安全。
     */
    void systemCancel(String orderNo, String reason);

    /** 确认收货（已发货 → 已完成） */
    void receive(Long userId, String orderNo);

    /**
     * 用户申请退款（PAID/SHIPPED/DELIVERED，或已完成但在售后窗口内（默认 7 天，P1-2）；
     * 被驳回后可再次申请）。申请不直接动钱，进入商家审核队列。
     *
     * @param lines 按行退款明细（P3-1 部分退款）。null / 空表示整单全额退款；
     *              非空时按行计算退款额，订单状态保持不变、只回补选中行的库存，
     *              用于「一箱里有几件坏了，只退那几件」的生鲜高频场景。
     */
    void applyRefund(Long userId, String orderNo, String reason, java.util.List<com.fresh.dto.RefundLine> lines);

    /**
     * 商家审核退款：approve=true 同意（原子执行退款：支付单置 REFUNDED、订单取消、
     * 库存回补、优惠券释放、积分回退、销量回退，全程 CAS 幂等）；
     * approve=false 驳回（可再次申请）。订单须属于本店。
     */
    void auditRefund(Long merchantId, String orderNo, boolean approve, String remark);

    /**
     * 商家主动取消订单（P2-1 缺货关单）：
     * <ul>
     *   <li>待支付（CREATED）：直接取消并回补库存/释放名额，无资金动作；</li>
     *   <li>已支付未发货（PAID 且未拣货未发货）：取消即原路退款，复用退款执行核心；</li>
     *   <li>已发货及之后：拒绝，须走退款审核（避免钱货两失）。</li>
     * </ul>
     * 与用户取消、系统取消共用同一套原子逻辑，保证三条路径行为一致。
     */
    void merchantCancel(Long merchantId, String orderNo, String reason);

    /** 支付成功回调（由 PaymentService 调用）：置为已支付 */
    void markPaid(Long orderId);

    /**
     * 商家视角：分页查询本店订单（可按状态过滤）。
     * 仅返回 merchantId 命中的订单，杜绝越权查看他人订单。
     */
    Page<OrderVO> pageByMerchant(Long merchantId, String status, String orderNo, long page, long size);

    /** 商家视角：订单详情（须属于本店） */
    OrderVO merchantDetail(Long merchantId, String orderNo);

    /**
     * 商家端「重新派单」：下单瞬间调度未命中（如运力满载/骑手离线）的自有渠道订单，
     * 商家可在运力恢复后手动重试调度。复用 claim() 的四硬门槛 + 行锁复核；
     * 仅 CREATED/PAID 且未挂骑手的自有单可重派，平台运力单与已发货单拒绝。
     */
    OrderVO redispatch(Long merchantId, String orderNo);

    /**
     * 结构性不可派订单降级：超服务半径 / 本店无骑手等重试永远失败的原因，
     * 由商家一键（或自动补派任务）把已支付未发货单转平台运力发单，避免永久挂在待发货。
     */
    OrderVO fallbackToPlatform(Long merchantId, String orderNo);

    /**
     * 自有运力自动补派（智能调度闭环）：定时扫描下单瞬间调度未命中（骑手满载/离线/超半径）
     * 的自有渠道订单，运力恢复后系统自动重跑调度引擎挂上骑手，商家无需手动重派。
     * 复用与 redispatch 相同的 claim() 四硬门槛 + 就近逻辑；仅处理 CREATED/PAID
     * 且未挂骑手的非 PLATFORM 单。返回本轮补派成功的订单数。
     */
    int autoRetryDispatch();

    /**
     * 配送地图数据（论文 4.4 可视化）：门店坐标 + 配送半径、收货地址坐标、骑手坐标。
     * 仅限订单本人查看；坐标缺失的项返回 null，前端降级隐藏。
     */
    DispatchMapVO dispatchMap(Long userId, String orderNo);

    /**
     * 精准赔付（D2 缺重补差 / D1 品质补偿）：仅向用户退回指定金额，
     * <b>不取消订单、不回补库存、不释放券/积分</b>——与 {@link #applyRefund} 整单退款不同，
     * 用于「商品还在、只赔缺重/瑕疵那部分」的场景。当前为 MOCK 渠道，直接落一条已赔付记录。
     *
     * @param userId   订单本人
     * @param orderNo  订单编号
     * @param reason   赔付原因（展示用）
     * @param amount   赔付金额（元，>0）
     */
    String compensate(Long userId, String orderNo, String reason, java.math.BigDecimal amount);

    /** 订单尚可赔付/补偿的余额（实付 - 已退款/已补偿累计），用于售后申请与审核的二次封顶 */
    java.math.BigDecimal compensableRemaining(Long orderId);

    /**
     * 平台介入判退：把商家已驳回的退款单重新置为可执行，并复用商家审核同款退款内核
     * （全额取消订单/部分回补库存/积分与结算冲回），保证两条审批路径行为一致。
     *
     * @param orderNo  订单编号
     * @param refundNo 被驳回的退款单号
     * @param remark   平台处理说明（写入退款单 audit_remark）
     * @return 实际执行的退款单号
     */
    String platformApproveRefund(String orderNo, String refundNo, String remark);
}
