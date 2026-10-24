package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 温度记录（论文「不足与展望」4.3：IoT 全程温控追溯）。
 *
 * <p>模拟 IoT 温度探针：定时对冷链/冷冻商品采样并落库，用于出库/发货前的「超温拦截」与
 * 全程温度追溯。{@code source} 区分数据来源（IOT_MOCK-模拟探针 / MANUAL-人工录入），
 * {@code status} 标记本次采样是否超标（OK/WARN）。毕设环境不接真实硬件，由
 * {@code ColdChainServiceImpl} 周期性生成模拟采样。</p>
 */
@Data
@TableName("temperature_record")
public class TemperatureRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商品 product.id */
    private Long productId;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 关联订单 order.id（在途探针采样/MQTT 带单上报时绑定，用于按订单追溯） */
    private Long orderId;

    /** 关联运单号（冷链订单发货时生成，用于承运侧温度追溯） */
    private String waybillNo;

    /** 采样时温区：COLD/FROZEN/NORMAL/AMBIENT */
    private String zone;

    /** 实测温度（℃） */
    private BigDecimal temp;

    /** 数据来源：IOT_MOCK-模拟探针 MANUAL-人工录入 */
    private String source;

    /** 是否超标：OK-正常 WARN-超温 */
    private String status;

    /** 采样时间 */
    private LocalDateTime recordedAt;

    private LocalDateTime createdAt;
}
