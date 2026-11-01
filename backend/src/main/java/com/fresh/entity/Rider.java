package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 骑手（论文「不足与展望」4.4：履约地理围栏 + 骑手调度引擎）。
 *
 * <p>毕设环境不接真实运力平台，骑手为模拟运力池（带坐标、可并单）。派单口径见
 * {@code RiderCapacity}：在「在线 + 有并单余量 + 收货地址在服务半径内 + 承诺时间内送得达」
 * 的候选里就近取一人。真实接入可替换为运力平台 API 的运力查询与派单。</p>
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

    /** 联系电话（骑手端登录凭据之一） */
    private String phone;

    /** 当前纬度（骑手端上报刷新） */
    private BigDecimal latitude;

    /** 当前经度（骑手端上报刷新） */
    private BigDecimal longitude;

    /** 同时在途单上限（并单容量）；1 即退化为「一人一单」 */
    private Integer maxLoad;

    /** 骑手服务半径(km)：收货地址超出该半径不参与派单 */
    private BigDecimal serviceRadiusKm;

    /** 骑手登录账号 user.id（role=RIDER），为空表示尚未开通骑手端 */
    private Long userId;

    /** 状态：IDLE-在线可派 DISPATCHED-占用中 OFFLINE-未上线（骑手端自报） */
    private String status;

    private java.time.LocalDateTime createdAt;
}
