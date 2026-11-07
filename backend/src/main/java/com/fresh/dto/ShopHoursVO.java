package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 门店营业时段（到店场景）：线上配送时段与线下到店时段独立表达。
 */
@Data
public class ShopHoursVO {

    private Long merchantId;

    private String shopName;

    /** 门店业态：SUPERMARKET-超市 LIFE-生活 */
    private String storeFormat;

    private String address;

    private BigDecimal latitude;

    private BigDecimal longitude;

    /** 线上配送时段 */
    private LocalTime onlineStart;

    private LocalTime onlineEnd;

    /** 线上时段对外文案；未配置时为「以门店公告为准」 */
    private String onlineHoursText;

    /** 线上营业状态：OPEN/CLOSED/UNKNOWN */
    private String onlineOpen;

    /** 线下到店时段 */
    private LocalTime offlineStart;

    private LocalTime offlineEnd;

    /** 到店时段对外文案；未配置时为「以门店公告为准」，不复用线上时段 */
    private String offlineHoursText;

    /** 到店营业状态：OPEN/CLOSED/UNKNOWN */
    private String offlineOpen;

    /** 服务端当前时间（校时基准，前端不做本地时钟推断） */
    private LocalTime serverTime;
}
