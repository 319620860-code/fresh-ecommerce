package com.fresh.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M6：安全响应头（含按项目资源来源放开的内容安全策略） */
class SecurityHeadersFilterTest {

    private MockHttpServletResponse run(String uri) throws Exception {
        SecurityHeadersFilter filter = new SecurityHeadersFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void setsCspWithProjectResourceOrigins() throws Exception {
        String csp = run("/").getHeader("Content-Security-Policy");

        assertTrue(csp != null && csp.contains("default-src 'self'"), "缺少 default-src： " + csp);
        // Element Plus 运行时注入行内样式，必须允许 inline 样式，否则整站无样式
        assertTrue(csp.contains("style-src 'self' 'unsafe-inline'"), csp);
        // 高德地图 SDK 与瓦片；AMap JS API 2.0 的 WebGL 渲染模块需要 'unsafe-eval'
        //（缺少时底图空白、报 WebGLRender is not a constructor），但仍不放行 inline 脚本
        assertTrue(csp.contains("script-src 'self' 'unsafe-eval' https://webapi.amap.com"), csp);
        assertTrue(!csp.contains("script-src 'self' 'unsafe-inline'")
                && !csp.contains("script-src 'self' 'unsafe-eval' 'unsafe-inline'"), csp);
        // 商品图/头像外链 + base64 预览
        assertTrue(csp.contains("img-src 'self' data: blob:"), csp);
        assertTrue(csp.contains("object-src 'none'"), csp);
        assertTrue(csp.contains("frame-ancestors 'self'"), csp);
    }

    @Test
    void keepsExistingHardeningHeaders() throws Exception {
        MockHttpServletResponse response = run("/api/product/list");

        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
        assertEquals("SAMEORIGIN", response.getHeader("X-Frame-Options"));
        assertEquals("strict-origin-when-cross-origin", response.getHeader("Referrer-Policy"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test
    void doesNotForceNoStoreOnStaticAssets() throws Exception {
        MockHttpServletResponse response = run("/products/tomato.jpg");
        assertEquals(null, response.getHeader("Cache-Control"));
    }
}
