package com.fresh.service;

import com.fresh.common.BizException;
import com.fresh.dto.ShopHoursVO;
import com.fresh.entity.Merchant;
import com.fresh.mapper.MerchantMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 门店营业时段服务：校时、到店状态、空值不回退线上时段。
 */
class StoreHoursServiceTest {

    private static final LocalTime NOW = LocalTime.of(12, 0);

    private StoreHoursService service(MerchantMapper mapper) {
        StoreHoursService service = new StoreHoursService();
        ReflectionTestUtils.setField(service, "merchantMapper", mapper);
        return service;
    }

    private Merchant merchant() {
        Merchant m = new Merchant();
        m.setId(1L);
        m.setShopName("鲜达测试店");
        m.setAuditStatus("APPROVED");
        m.setBusinessStart(LocalTime.of(8, 0));
        m.setBusinessEnd(LocalTime.of(22, 0));
        return m;
    }

    @Test
    @DisplayName("线下为空：到店文案为「以门店公告为准」，状态 UNKNOWN，线上时段照常展示")
    void emptyOfflineDoesNotReuseOnline() {
        MerchantMapper mapper = mock(MerchantMapper.class);
        when(mapper.selectById(1L)).thenReturn(merchant());

        ShopHoursVO vo = service(mapper).shopHours(1L);

        assertEquals("08:00–22:00", vo.getOnlineHoursText());
        assertEquals("以门店公告为准", vo.getOfflineHoursText());
        assertEquals("UNKNOWN", vo.getOfflineOpen());
        assertNull(vo.getOfflineStart());
    }

    @Test
    @DisplayName("线下 09:00–21:00：12:00 为 OPEN，文案为 09:00–21:00")
    void configuredOfflineShowsOpen() {
        Merchant m = merchant();
        m.setOfflineStart(LocalTime.of(9, 0));
        m.setOfflineEnd(LocalTime.of(21, 0));
        MerchantMapper mapper = mock(MerchantMapper.class);
        when(mapper.selectById(1L)).thenReturn(m);

        ShopHoursVO vo = service(mapper).snapshot(m, NOW);

        assertEquals("09:00–21:00", vo.getOfflineHoursText());
        assertEquals("OPEN", vo.getOfflineOpen());
    }

    @Test
    @DisplayName("未过审门店不对外暴露营业时段")
    void unapprovedShopRejected() {
        Merchant m = merchant();
        m.setAuditStatus("PENDING");
        MerchantMapper mapper = mock(MerchantMapper.class);
        when(mapper.selectById(1L)).thenReturn(m);

        assertThrows(BizException.class, () -> service(mapper).shopHours(1L));
    }

    @Test
    @DisplayName("校时：半对与倒序在保存前拒绝，整体留空放行")
    void validateOfflineHours() {
        StoreHoursService service = service(mock(MerchantMapper.class));

        service.validateOfflineHours(null, null);
        assertThrows(BizException.class, () -> service.validateOfflineHours(LocalTime.of(9, 0), null));
        assertThrows(BizException.class,
                () -> service.validateOfflineHours(LocalTime.of(21, 0), LocalTime.of(9, 0)));
    }
}
