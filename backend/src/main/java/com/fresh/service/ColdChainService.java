package com.fresh.service;

import com.fresh.dto.ColdChainIssueVO;
import com.fresh.entity.TemperatureRecord;

import java.util.List;

/**
 * 冷链温控服务（论文「不足与展望」4.3：多温区 + IoT 全程温控 + 超温拦截）。
 */
public interface ColdChainService {

    /**
     * 发货/出库前温控合规校验：订单内任一冷链商品温度超标则抛出 BizException 禁止发货。
     * 无温度记录时视为合规（避免阻断正常流程）。
     */
    void assertShippable(Long orderId, List<Long> productIds);

    /**
     * 不抛异常的温控体检：最近 3 条采样任一超温/告警即返回首个异常详情。
     * 用于结算前置提示、订单「暂缓发货」横幅与支付后告警，避免用户付款后才发现无法履约。
     */
    ColdChainIssueVO findBreach(List<Long> productIds);

    /**
     * 入库前温控合规校验：冷链商品所属温区最近 3 条采样任一超温即抛 BizException 禁止入库。
     * 温区环境失控时不应收新货进区（与发货拦截同一采样口径，避免「带病入库」）。
     * 非冷链商品或无温度记录时视为合规。
     */
    void assertStorable(Long productId);

    /** 某商品最近 N 条温度记录（追溯用） */
    List<TemperatureRecord> recent(Long productId, int limit);

    /** 某订单绑定的温度记录（发货后的在途探针/MQTT 上报，按时间倒序） */
    List<TemperatureRecord> recentByOrder(Long orderId, int limit);

    /**
     * 模拟 IoT 探针采样（定时任务 + 管理端手动触发）。
     *
     * @return 本轮实际写入的温度采样条数
     */
    int mockSample();

    /** 演示用：为某商品注入一次超温记录，使下次发货被拦截 */
    void injectBreach(Long productId);

    /**
     * 真实温度上报（骑手端 / 车载探针）：来源记 REPORT，按温区上下界判 OK 或 WARN。
     * 与 mockSample 的区别是数据来自外部设备真推进来，超温同样会让后续发货被拦截。
     *
     * @param orderId   在途订单（可空）
     * @param productId 冷链商品
     * @param temp      摄氏温度
     * @param waybillNo 运单号（可空，缺省按 CC+订单号补）
     * @return 写入的温度记录
     */
    TemperatureRecord report(Long orderId, Long productId, java.math.BigDecimal temp, String waybillNo);
}
