package com.fresh.service;

import com.fresh.entity.Rider;

import java.util.List;

/**
 * 地理服务（论文「不足与展望」4.4：履约地理围栏 + 骑手调度引擎）。
 */
public interface GeoService {

    /** 球面两点直线距离（km），Haversine 公式 */
    double haversine(double lat1, double lng1, double lat2, double lng2);

    /** 地址是否落在配送半径内（地理围栏） */
    boolean withinRadius(double distanceKm, double radiusKm);

    /** 预计送达时长（分钟）：直线距离 / 配送速度 + 固定拣货打包缓冲 */
    int etaMinutes(double distanceKm, boolean halfHour);

    /** 就近匹配：从空闲骑手池中挑选离目标点最近者（贪心）；无空闲则返回 null */
    Rider nearestRider(List<Rider> idleRiders, double lat, double lng);
}
