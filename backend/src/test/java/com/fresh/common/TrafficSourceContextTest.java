package com.fresh.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 渠道标记清洗判据：外部可写、会落库并进商家后台，所以白名单必须硬。
 * 期望值与镜像 {@code web-preview/lib/traffic-source.js} 及 {@code tests/traffic_source_check.cjs} 同表。
 */
class TrafficSourceContextTest {

    @Test
    @DisplayName("合法渠道码原样保留（字母数字下划线短横，含中文以外常见形态）")
    void keepsValidCodes() {
        assertEquals("moments-post", TrafficSourceContext.sanitize("moments-post"));
        assertEquals("Campus_QR_01", TrafficSourceContext.sanitize("Campus_QR_01"));
        assertEquals("a1", TrafficSourceContext.sanitize("  a1  "));
    }

    @Test
    @DisplayName("非法输入一律归 null：空串、超长、带符号、带标签、带协议")
    void rejectsEverythingElse() {
        assertNull(TrafficSourceContext.sanitize(null));
        assertNull(TrafficSourceContext.sanitize("   "));
        assertNull(TrafficSourceContext.sanitize("<script>alert(1)</script>"));
        assertNull(TrafficSourceContext.sanitize("a'b\"c"));
        assertNull(TrafficSourceContext.sanitize("https://evil.example/x"));
        assertNull(TrafficSourceContext.sanitize("朋友圈 广告"));
        assertNull(TrafficSourceContext.sanitize("a".repeat(49)));
    }

    @Test
    @DisplayName("ThreadLocal 存取：非法值等于没设置，clear 后取不到（线程复用不能串号）")
    void threadLocalLifecycle() {
        TrafficSourceContext.clear();
        TrafficSourceContext.set("<img src=x onerror=1>");
        assertNull(TrafficSourceContext.get());
        TrafficSourceContext.set("poster");
        assertEquals("poster", TrafficSourceContext.get());
        TrafficSourceContext.clear();
        assertNull(TrafficSourceContext.get());
    }
}
