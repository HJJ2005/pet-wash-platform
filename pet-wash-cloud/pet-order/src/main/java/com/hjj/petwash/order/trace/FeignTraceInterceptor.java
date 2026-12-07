package com.hjj.petwash.order.trace;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Feign 透传 traceId。
 *
 * Feign 的 RequestInterceptor 会在每次发起 HTTP 调用前被回调，
 * 这里把当前线程 MDC 里的 traceId 塞进请求头，下游的 TraceIdFilter
 * 就能接到同一个值，把整条链路串起来。
 *
 * 为什么能直接从 MDC 拿：Feign 默认是同步调用，与业务在同一个线程；
 * 如果以后改成异步/Hystrix 线程隔离，就取不到了，需要显式传递。
 */
@Component
public class FeignTraceInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        String traceId = MDC.get(TraceIdFilter.TRACE_MDC_KEY);
        if (traceId != null && !traceId.isEmpty()) {
            template.header(TraceIdFilter.TRACE_HEADER, traceId);
        }
    }
}
