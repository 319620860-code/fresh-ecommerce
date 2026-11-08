package com.fresh.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("隐私脱敏：与 Mock lib/util.js 同口径")
class PrivacyMaskTest {

    @Test
    @DisplayName("姓名留姓氏，最多两位星号")
    void maskName() {
        assertEquals("", PrivacyMask.maskName(null));
        assertEquals("", PrivacyMask.maskName("  "));
        assertEquals("张", PrivacyMask.maskName("张"));
        assertEquals("张*", PrivacyMask.maskName("张三"));
        assertEquals("张**", PrivacyMask.maskName("张三丰"));
    }

    @Test
    @DisplayName("手机留前三后四，短号原样")
    void maskPhone() {
        assertEquals("", PrivacyMask.maskPhone(null));
        assertEquals("138****1234", PrivacyMask.maskPhone("13800001234"));
        assertEquals("1234", PrivacyMask.maskPhone("1234"));
    }

    @Test
    @DisplayName("地址只到区县")
    void maskAddress() {
        assertEquals("", PrivacyMask.maskAddress(null));
        assertEquals("四川省成都市武侯区***", PrivacyMask.maskAddress("四川省成都市武侯区科华北路 1 号"));
        assertEquals("四川省绵阳市涪城区***", PrivacyMask.maskAddress("四川省绵阳市涪城区临园路"));
        assertEquals("科创路十八号二号楼***", PrivacyMask.maskAddress("科创路十八号二号楼"));
    }
}
