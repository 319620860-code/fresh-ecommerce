package com.fresh.algorithm;

import java.time.LocalDate;

/**
 * 天气外生因子接口（论文「不足与展望」4.1：融合天气特征）。
 *
 * <p>销量预测除历史时序外，还受天气显著影响（暴雨/高温推高线上生鲜订单）。本接口是
 * <b>预留的算法内核插槽</b>：生产环境应接入真实气象 API（如和风天气/彩云）实现
 * {@code RealWeatherFactor}，毕设环境无外部服务，故仅提供 {@code NoopWeatherFactor}
 * （恒为 1.0，不改变预测）与 {@code DemandFactors.ConfigurableWeatherFactor}
 * （按 {@code forecast.weather.factors} 配置表生效，便于演示「开关 + 因子」机制）。</p>
 *
 * <p><b>合规边界</b>：本系统绝不伪造任何第三方天气服务调用；{@code factor()} 永远返回
 * 本地可计算的确定值，外部数据接入由实现类自行负责。</p>
 */
public interface WeatherFactor {

    /**
     * @param date 预测目标日
     * @return 天气乘性因子，>1 表示天气推高需求，1.0 表示无影响
     */
    double factor(LocalDate date);

    /**
     * @return 该因子提供方当前是否可用（Noop 返回 false，配置表/真实 API 返回 true）
     */
    boolean available();

    /**
     * @param date 预测目标日
     * @return 该日天气的中文描述（如「中雨」「雷雨」），无影响/不可用时返回空串，供前端备注展示
     */
    default String describe(LocalDate date) {
        return "";
    }
}
