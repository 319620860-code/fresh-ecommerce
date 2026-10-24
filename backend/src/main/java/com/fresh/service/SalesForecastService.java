package com.fresh.service;

import com.fresh.dto.SalesForecastVO;

/**
 * 销量预测服务。
 */
public interface SalesForecastService {

    /**
     * 预测本店未来销量。
     *
     * @param userId      当前登录用户（商家）
     * @param horizon     预测天数
     * @param historyDays 训练所用历史天数
     */
    SalesForecastVO forecast(Long userId, int horizon, int historyDays);
}
