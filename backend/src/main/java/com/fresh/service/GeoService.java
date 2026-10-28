package com.fresh.service;

/**
 * 地理服务（论文「不足与展望」4.4：履约地理围栏 + 简化 ETA）。
 */
public interface GeoService {

    /** 球面两点直线距离（km），Haversine 公式 */
    double haversine(double lat1, double lng1, double lat2, double lng2);

    /** 地址是否落在配送半径内（地理围栏） */
    boolean withinRadius(double distanceKm, double radiusKm);

    /** 预计送达时长（分钟）：直线距离 / 配送速度 + 固定拣货打包缓冲 */
    int etaMinutes(double distanceKm, boolean halfHour);
}
