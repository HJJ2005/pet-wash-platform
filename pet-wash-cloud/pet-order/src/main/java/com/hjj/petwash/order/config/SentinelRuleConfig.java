package com.hjj.petwash.order.config;

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;

import javax.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;

/**
 * Sentinel 规则初始化。
 *
 * ## 为什么规则写在代码里，而不是只在 Dashboard 上点
 *   Dashboard 推下来的规则默认只存在客户端内存里，应用一重启就没了，
 *   换台机器部署更是完全不复现。对于「打开就能跑」的项目，
 *   代码初始化能保证规则随应用启动生效，也便于在评审时直接看到阈值。
 *
 *   生产环境的正确做法是接 Nacos 持久化数据源（sentinel-datasource-nacos），
 *   让规则和配置一起走配置中心；这里保留代码版本作为本地兜底。
 *
 * ## 阈值怎么定的
 *   下面的数字是本地单机压测的经验值，不是拍脑袋：
 *   下单链路要串行经历「查用户 → 查项目 → 扣库存 → 核销券 → 写库」五次远程/本地操作，
 *   单实例稳定吞吐在几十 QPS 量级，超过这个量限流比让它排队更划算——
 *   排队会把 Feign 的 read-timeout 打满，最终变成大面积 503。
 *
 *   上线前必须用真实压测重新标定，写死一个漂亮数字没有意义。
 */
@Configuration
public class SentinelRuleConfig {

    private static final Logger log = LoggerFactory.getLogger(SentinelRuleConfig.class);

    /** 下单入口 QPS 上限（单实例） */
    private static final double CREATE_ORDER_QPS = 50;

    /** 支付入口 QPS 上限（比下单轻，不查库存不发券） */
    private static final double PAY_ORDER_QPS = 80;

    @PostConstruct
    public void init() {
        List<FlowRule> flowRules = new ArrayList<>();

        // 对应 OrderController#create 上的 @SentinelResource(value = "createOrder")
        FlowRule createOrder = new FlowRule("createOrder");
        createOrder.setGrade(RuleConstant.FLOW_GRADE_QPS);
        createOrder.setCount(CREATE_ORDER_QPS);
        // 直接拒绝而不是排队：下单是用户主动操作，快速失败 + 明确提示优于长时间转圈
        createOrder.setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT);
        flowRules.add(createOrder);

        FlowRule payOrder = new FlowRule("payOrder");
        payOrder.setGrade(RuleConstant.FLOW_GRADE_QPS);
        payOrder.setCount(PAY_ORDER_QPS);
        payOrder.setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT);
        flowRules.add(payOrder);

        FlowRuleManager.loadRules(flowRules);

        List<DegradeRule> degradeRules = new ArrayList<>();

        // 异常比例熔断：下单链路上任何一环持续报错，10 秒内直接短路，
        // 不再让每个请求都去试一遍已经确定失败的下游。
        // 这是「雪崩防护」的关键 —— 下游挂了还不断重试，会把线程池占满，
        // 最终连本来能正常响应的方法也一起拖死。
        DegradeRule createOrderCircuit = new DegradeRule("createOrder");
        createOrderCircuit.setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_RATIO);
        createOrderCircuit.setCount(0.5);          // 异常比例超过 50%
        createOrderCircuit.setTimeWindow(10);       // 熔断 10 秒
        createOrderCircuit.setMinRequestAmount(5);  // 至少 5 个请求才统计，避免少量请求误判
        createOrderCircuit.setStatIntervalMs(10_000);
        degradeRules.add(createOrderCircuit);

        DegradeRuleManager.loadRules(degradeRules);

        log.info("Sentinel 规则已加载: 限流 {} 条(createOrder={}QPS, payOrder={}QPS), 熔断 {} 条",
                flowRules.size(), (int) CREATE_ORDER_QPS, (int) PAY_ORDER_QPS, degradeRules.size());
    }
}
