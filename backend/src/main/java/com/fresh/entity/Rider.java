package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 骑手（论文「不足与展望」4.4：履约地理围栏 + 骑手调度引擎）。
 *
 * <p>毕设环境不接真实运力平台，骑手为模拟运力池（带坐标）。下单时由
 * {@code GeoService} 按「收货地址就近 + 空闲优先」贪心匹配最近骑手，并估算 ETA。
 * 真实接入可替换为运力平台 API 的运力查询与派单。</p>
 */
@Data
@TableName("rider")
public class Rider {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属商家 merchant.id（运力归属） */
    private Long merchantId;

    /** 骑手姓名 */
    private String name;

    /** 联系电话 */
    private String phone;

    /** 当前纬度 */
    private BigDecimal latitude;

    /** 当前经度 */
    private BigDecimal longitude;

    /** 状态：IDLE-空闲 DISPATCHED-已派单 */
    private String status;

    private java.time.LocalDateTime createdAt;
}
