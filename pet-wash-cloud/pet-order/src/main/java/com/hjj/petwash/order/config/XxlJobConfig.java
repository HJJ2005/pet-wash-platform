package com.hjj.petwash.order.config;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * XXL-JOB 执行器配置。
 *
 * ## 执行器是什么
 * 调度中心（admin）只负责「什么时候触发」，真正的活儿由执行器干。
 * 执行器就是一个注册到调度中心的应用，内部跑着 Netty 服务（默认 9999 端口），
 * 等 admin 通过 HTTP 派发任务过来。
 *
 * ## 为什么 order 只引 xxl-job-core
 * admin 是独立部署的一套 Web 系统（自带数据库），业务服务只需要 core
 * 把自己注册成执行器即可。把 admin 打进业务服务是最常见的误区 ——
 * 那会让每个服务都带一份调度中心，互相抢任务。
 *
 * ## 心跳与自动发现
 * 执行器启动后会周期性（30 秒）向 admin 上报自己的地址，
 * 所以 admin 里配的「执行器地址」留空也能自动发现（address_type=0 自动注册）。
 */
@Slf4j
@Configuration
public class XxlJobConfig {

    @Value("${xxl.job.admin.addresses:http://127.0.0.1:8088/xxl-job-admin}")
    private String adminAddresses;

    @Value("${xxl.job.accessToken:${XXL_JOB_ACCESS_TOKEN:}}")
    private String accessToken;

    @Value("${xxl.job.executor.appname:pet-wash-order-executor}")
    private String appname;

    @Value("${xxl.job.executor.port:9999}")
    private int port;

    @Value("${xxl.job.executor.logpath:./logs/xxl-job}")
    private String logPath;

    @Value("${xxl.job.executor.logretentiondays:7}")
    private int logRetentionDays;

    @Bean
    public XxlJobSpringExecutor xxlJobExecutor() {
        log.info("初始化 XXL-JOB 执行器 appname={} admin={} port={}", appname, adminAddresses, port);
        XxlJobSpringExecutor executor = new XxlJobSpringExecutor();
        executor.setAdminAddresses(adminAddresses);
        executor.setAccessToken(accessToken);
        executor.setAppname(appname);
        executor.setPort(port);
        executor.setLogPath(logPath);
        executor.setLogRetentionDays(logRetentionDays);
        return executor;
    }
}
