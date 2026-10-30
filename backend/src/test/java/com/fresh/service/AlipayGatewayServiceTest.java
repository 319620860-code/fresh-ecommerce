package com.fresh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlipayGatewayServiceTest {

    @Test
    @DisplayName("表单 action 的裸 & 被转义，notify_url 不再被浏览器解析成 ¬ify_url")
    void escapesBareAmpersandsInAction() {
        String html = "<form action=\"https://openapi-sandbox.dl.alipaydev.com/gateway.do"
                + "?method=alipay.trade.page.pay&return_url=https%3A%2F%2Fexample.com%2Freturn"
                + "&notify_url=https%3A%2F%2Fexample.com%2Fnotify\">"
                + "<input type=\"hidden\" name=\"biz_content\" value=\"{}\"></form>";

        String safe = AlipayGatewayService.browserSafeForm(html);

        assertTrue(safe.contains("&amp;return_url="));
        assertTrue(safe.contains("&amp;notify_url="));
        assertFalse(safe.contains("&return_url="));
        assertFalse(safe.contains("&notify_url="));
        assertTrue(safe.contains("<input type=\"hidden\" name=\"biz_content\" value=\"{}\">"));
    }

    @Test
    @DisplayName("已转义的 &amp; 不会二次转义")
    void keepsExistingEntities() {
        String html = "<form action=\"https://openapi.alipay.com/gateway.do?a=1&amp;b=2\"></form>";
        assertEquals(html, AlipayGatewayService.browserSafeForm(html));
    }

    @Test
    @DisplayName("无 action 或空表单原样返回")
    void toleratesMissingAction() {
        assertEquals("<div></div>", AlipayGatewayService.browserSafeForm("<div></div>"));
        assertNull(AlipayGatewayService.browserSafeForm(null));
    }
}
