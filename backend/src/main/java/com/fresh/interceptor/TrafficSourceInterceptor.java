package com.fresh.interceptor;

import com.fresh.common.TrafficSourceContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 渠道标记拦截器：把请求头 {@code X-Traffic-Source} 收进 {@link TrafficSourceContext}，
 * 由建单唯一真源落库，请求结束即清理（ThreadLocal 不清会串到复用线程的下个请求上）。
 *
 * <p>不参与鉴权、不判角色：落地页带来的渠道标记本来就在访客态产生，未登录浏览、
 * 登录后再下单也要能带上，所以必须在鉴权之前/独立于鉴权执行。</p>
 */
@Component
public class TrafficSourceInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Traffic-Source";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        TrafficSourceContext.set(request.getHeader(HEADER));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        TrafficSourceContext.clear();
    }
}
