package com.fresh.common;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 真实客户端 IP 解析：覆盖 nginx（X-Real-IP）与 Cloudflare Tunnel（CF-Connecting-IP）两条链路，
 * 以及不可信直连忽略全部头部、永不采信 X-Forwarded-For 的红线。
 *
 * <p>线上 tunnel 场景：cloudflared 连 127.0.0.1:8081，不写 X-Real-IP，只带 CF-Connecting-IP。
 * 若这里退化成 RemoteAddr，全站用户会共用 127.0.0.1 一个桶，登录锁定与限流互相误伤。</p>
 */
@DisplayName("ClientIpResolver：反代 / tunnel / 伪造头")
class ClientIpResolverTest {

    private static HttpServletRequest req(String remote, String realIp, String cfIp, String xff) {
        HttpServletRequest r = mock(HttpServletRequest.class);
        // 先给所有头一个 null 默认值，再逐个覆写；Mockito 后设置的桩优先
        when(r.getHeader(anyString())).thenReturn(null);
        when(r.getRemoteAddr()).thenReturn(remote);
        if (realIp != null) {
            when(r.getHeader("X-Real-IP")).thenReturn(realIp);
        }
        if (cfIp != null) {
            when(r.getHeader("CF-Connecting-IP")).thenReturn(cfIp);
        }
        if (xff != null) {
            when(r.getHeader("X-Forwarded-For")).thenReturn(xff);
        }
        return r;
    }

    @Test
    @DisplayName("① 本机直连 + X-Real-IP：取 nginx 覆写值")
    void localWithRealIp() {
        assertEquals("203.0.113.7", ClientIpResolver.resolve(
                req("127.0.0.1", "203.0.113.7", null, "1.1.1.1, 2.2.2.2")));
    }

    @Test
    @DisplayName("② 本机直连 + 仅 CF-Connecting-IP：取 tunnel 注入值")
    void localWithCfConnectingIp() {
        assertEquals("198.51.100.23", ClientIpResolver.resolve(
                req("127.0.0.1", null, "198.51.100.23", "9.9.9.9")));
        assertEquals("198.51.100.23", ClientIpResolver.resolve(
                req("::1", null, "198.51.100.23", null)));
        assertEquals("198.51.100.23", ClientIpResolver.resolve(
                req("::ffff:127.0.0.1", null, "198.51.100.23", null)));
    }

    @Test
    @DisplayName("③ 本机直连 + 畸形头：丢弃并退化为 127.0.0.1，绝不借用 XFF")
    void localWithMalformedHeaders() {
        assertEquals("127.0.0.1", ClientIpResolver.resolve(
                req("127.0.0.1", "not-an-ip", "203.0.113.9:8080", "8.8.8.8")));
        assertEquals("127.0.0.1", ClientIpResolver.resolve(
                req("127.0.0.1", "203.0.113.9; DROP", "abcdef", "8.8.8.8")));
        assertEquals("127.0.0.1", ClientIpResolver.resolve(
                req("127.0.0.1", null, "1".repeat(60), null)));
        assertEquals("127.0.0.1", ClientIpResolver.resolve(
                req("127.0.0.1", null, null, "8.8.8.8")));
    }

    @Test
    @DisplayName("④ 外部直连 + 各种头：一律忽略头部，只认 RemoteAddr")
    void externalIgnoresAllHeaders() {
        assertEquals("198.18.0.9", ClientIpResolver.resolve(
                req("198.18.0.9", "203.0.113.7", "203.0.113.8", "1.1.1.1, 2.2.2.2")));
        assertEquals("198.18.0.9", ClientIpResolver.resolve(
                req("198.18.0.9", null, null, "6.6.6.6")));
    }

    @Test
    @DisplayName("优先级：X-Real-IP 优于 CF-Connecting-IP")
    void realIpWinsOverCf() {
        assertEquals("203.0.113.7", ClientIpResolver.resolve(
                req("127.0.0.1", "203.0.113.7", "198.51.100.23", null)));
    }

    @Test
    @DisplayName("默认受信网段：TRUSTED_PROXY_IPS 为空也认回环与内网")
    void defaultTrustedRanges() {
        for (String remote : new String[]{"127.0.0.1", "::1", "0:0:0:0:0:0:0:1",
                "10.1.2.3", "192.168.1.9", "172.16.0.1", "172.31.255.254"}) {
            assertEquals("203.0.113.7", ClientIpResolver.resolve(
                    req(remote, "203.0.113.7", null, null)), remote);
        }
        for (String remote : new String[]{"172.15.0.1", "172.32.0.1", "8.8.8.8"}) {
            assertEquals(remote, ClientIpResolver.resolve(
                    req(remote, "203.0.113.7", "198.51.100.23", null)), remote);
        }
    }

    @Test
    @DisplayName("IPv6 头值与 IPv4-mapped 写法归一")
    void ipv6AndMapped() {
        assertEquals("2001:db8::1", ClientIpResolver.resolve(
                req("127.0.0.1", null, "2001:db8::1", null)));
        assertEquals("203.0.113.7", ClientIpResolver.resolve(
                req("127.0.0.1", "::ffff:203.0.113.7", null, null)));
    }
}
