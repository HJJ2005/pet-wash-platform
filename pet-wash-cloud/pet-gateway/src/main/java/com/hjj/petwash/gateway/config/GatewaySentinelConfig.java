package com.hjj.petwash.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiDefinition;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.BlockRequestHandler;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.annotation.PostConstruct;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 网关限流：按路由维度限制单位时间内的请求数。
 *
 * ## 为什么限流要放在网关，而不是只放在各服务
 *   服务里的 @SentinelResource 限的是「本服务能处理多少」，
 *   但请求已经穿过网关、占用了网关的连接和线程才被拒绝 —— 流量洪峰时
 *   网关先被打满，后面的服务连拒绝的机会都没有。
 *   放在网关是「最外层漏斗」，代价最小：请求还没进入业务链路就被挡回去。
 *
 * ## 为什么用 GatewayFlowRule 而不是普通 FlowRule
 *   普通 FlowRule 的资源名是方法/接口粒度，网关没有这些方法调用点。
 *   GatewayFlowRule 作用在路由 id 上（pet-order / pet-user ...），
 *   天然对应 yml 里配的 routes，规则和路由一一对得上，排查时不会混淆。
 *
 * ## 阈值
 *   网关的单实例吞吐远高于业务服务（只做转发和鉴权），所以这里的值
 *   比 order 服务内部的 50 QPS 宽得多。真正的瓶颈保护在服务内部，
 *   网关限流的作用是「防止某个路由把整个网关拖垮」，属于兜底而非精细控制。
 */
@Configuration
public class GatewaySentinelConfig {

    private static final Logger log = LoggerFactory.getLogger(GatewaySentinelConfig.class);

    /** 普通路由的默认 QPS 上限 */
    private static final double DEFAULT_ROUTE_QPS = 200;

    /** 下单路由单独收紧：下单链路最长（查用户→查项目→扣库存→核销券→写库） */
    private static final double ORDER_ROUTE_QPS = 100;

    @PostConstruct
    public void init() {
        initBlockHandler();
        initGatewayRules();
    }

    /**
     * 自定义限流响应。
     *
     * Sentinel 默认返回 429 + 纯文本 "Blocked by Sentinel (flow limiting)"，
     * 前端拿到的结构和正常响应完全不一样，解析必然失败。
     * 这里统一成和业务接口一致的 JSON 结构（success / code / message），
     * 前端只要按一套逻辑解析即可。
     */
    private void initBlockHandler() {
        BlockRequestHandler handler = (ServerWebExchange exchange, Throwable t) -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", false);
            body.put("code", 429);
            body.put("message", "请求过于频繁，请稍后重试");
            return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Mono.just(body), Map.class);
        };
        GatewayCallbackManager.setBlockHandler(handler);
    }

    /**
     * 按路由 id 配置限流规则。
     *
     * setIntervalSec(1) 表示「每秒」这个统计窗口。
     * 路由 id 必须和 application.yml 里 spring.cloud.gateway.routes[].id 一致，
     * 写错不会报错，只是规则永远不命中 —— 这是网关限流最常见的坑。
     */
    private void initGatewayRules() {
        Set<GatewayFlowRule> rules = new HashSet<>();

        String[] routes = {
                "pet-user", "pet-catalog", "pet-order",
                "pet-inventory", "pet-notification", "pet-report"
        };
        for (String route : routes) {
            double qps = "pet-order".equals(route) ? ORDER_ROUTE_QPS : DEFAULT_ROUTE_QPS;
            rules.add(new GatewayFlowRule(route)
                    .setCount(qps)
                    .setIntervalSec(1));
        }

        GatewayRuleManager.loadRules(rules);
        log.info("网关限流规则已加载: {} 条路由（pet-order={}QPS，其余={}QPS）",
                rules.size(), (int) ORDER_ROUTE_QPS, (int) DEFAULT_ROUTE_QPS);
    }
}
