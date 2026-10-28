package com.fresh.service.impl;

import com.fresh.service.GeoService;
import org.springframework.stereotype.Service;

/**
 * 地理服务实现（论文「不足与展望」4.4）。
 *
 * <p>全部为本地可计算的几何内核，不依赖任何地图 API：</p>
 * <ul>
 *   <li><b>地理围栏</b>：Haversine 直线距离 ≤ 商家配送半径即视为可配送；</li>
 *   <li><b>简化 ETA</b>：直线距离 / 模式速度 + 固定拣货打包缓冲，作为预计送达时长。</li>
 * </ul>
 * <p>就近派单与运力占用在 {@code RiderCapacityService}，本类只提供距离与时长计算。
 * 真实接入可将 haversine 替换为地图路径规划里程。</p>
 */
@Service
public class GeoServiceImpl implements GeoService {

    /** 地球平均半径（km） */
    private static final double EARTH_R = 6371.0;
    /** 固定拣货打包缓冲（分钟） */
    private static final int PICKUP_BUFFER = 10;
    /** 标准配送速度（km/h） */
    private static final double STD_SPEED = 25.0;
    /** 半小时达配送速度（km/h，模拟骑手飞速） */
    private static final double HH_SPEED = 40.0;

    @Override
    public double haversine(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return EARTH_R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    @Override
    public boolean withinRadius(double distanceKm, double radiusKm) {
        return radiusKm > 0 && distanceKm <= radiusKm;
    }

    @Override
    public int etaMinutes(double distanceKm, boolean halfHour) {
        double speed = halfHour ? HH_SPEED : STD_SPEED;
        return (int) Math.ceil(distanceKm / speed * 60.0) + PICKUP_BUFFER;
    }
}
