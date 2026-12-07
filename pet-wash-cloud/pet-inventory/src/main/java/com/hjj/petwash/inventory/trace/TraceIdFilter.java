package com.hjj.petwash.inventory.trace;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;

/**
 * TraceId 过滤器。
 *
 * ## 解决什么问题
 * 一个下单请求会经过 order → inventory → user 三个服务，
 * 每个服务各打各的日志。没有 traceId 时，出问题只能靠时间戳猜，
 * 服务一多就完全没法定位「这一次请求到底在哪个环节慢了/错了」。
 *
 * ## 机制
 *   1. 入口（网关或第一个服务）：header 里没有 X-Trace-Id，就生成一个
 *   2. 下游服务：从 header 取出来，不重新生成
 *   3. 放进 MDC，日志 pattern 用 %X{traceId} 打印
 *   4. 请求结束必须清理 MDC，否则线程复用会把 traceId 串到下一个请求上
 *
 * 第 4 点是这类 Filter 最容易漏的地方：Tomcat 线程是池化的，
 * 不清理就会出现「A 用户的日志里混进 B 用户的 traceId」。
 */
@Slf4j
@Component
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_HEADER = "X-Trace-Id";
    public static final String TRACE_MDC_KEY = "traceId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String traceId = request.getHeader(TRACE_HEADER);
        if (traceId == null || traceId.trim().isEmpty()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }

        MDC.put(TRACE_MDC_KEY, traceId);
        response.setHeader(TRACE_HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(TRACE_MDC_KEY);
        }
    }
}
