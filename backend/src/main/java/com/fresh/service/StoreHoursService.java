package com.fresh.service;

import com.fresh.algorithm.StoreHoursRules;
import com.fresh.common.BizException;
import com.fresh.dto.ShopHoursVO;
import com.fresh.entity.Merchant;
import com.fresh.mapper.MerchantMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalTime;
import java.time.ZoneId;

/**
 * 门店营业时段：校时、到店状态与对外查询。
 *
 * <p>线上时段只服务配送判定（business_start/business_end），线下时段只服务到店场景
 * （offline_start/offline_end）；两者独立，线下为空时对外展示「以门店公告为准」。</p>
 */
@Service
public class StoreHoursService {

    private static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired
    private MerchantMapper merchantMapper;

    /** 服务端校时基准（Asia/Shanghai）；截断纳秒，避免接口时间带小数位 */
    public LocalTime now() {
        return LocalTime.now(CN_ZONE).withNano(0);
    }

    /** 保存前校时：整体留空合法；只填一半或顺序颠倒直接拒绝 */
    public void validateOfflineHours(LocalTime start, LocalTime end) {
        String error = StoreHoursRules.validationError(start, end);
        if (error != null) {
            throw new BizException(error);
        }
    }

    /** 到店查询：仅已过审门店对外可见 */
    public ShopHoursVO shopHours(Long merchantId) {
        Merchant m = merchantId == null ? null : merchantMapper.selectById(merchantId);
        if (m == null || !"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("门店不存在或未上线");
        }
        return snapshot(m, now());
    }

    /** 由门店记录生成营业时段快照（列表批量场景复用，避免逐店查询） */
    public ShopHoursVO snapshot(Merchant m, LocalTime now) {
        ShopHoursVO vo = new ShopHoursVO();
        vo.setMerchantId(m.getId());
        vo.setShopName(m.getShopName());
        vo.setStoreFormat(m.getStoreFormat());
        vo.setAddress(m.getAddress());
        vo.setLatitude(m.getLatitude());
        vo.setLongitude(m.getLongitude());
        vo.setOnlineStart(m.getBusinessStart());
        vo.setOnlineEnd(m.getBusinessEnd());
        vo.setOnlineHoursText(StoreHoursRules.hoursText(m.getBusinessStart(), m.getBusinessEnd()));
        vo.setOnlineOpen(StoreHoursRules.openStatus(m.getBusinessStart(), m.getBusinessEnd(), now));
        vo.setOfflineStart(m.getOfflineStart());
        vo.setOfflineEnd(m.getOfflineEnd());
        vo.setOfflineHoursText(StoreHoursRules.hoursText(m.getOfflineStart(), m.getOfflineEnd()));
        vo.setOfflineOpen(StoreHoursRules.openStatus(m.getOfflineStart(), m.getOfflineEnd(), now));
        vo.setServerTime(now);
        return vo;
    }
}
