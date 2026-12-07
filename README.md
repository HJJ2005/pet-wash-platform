# 宠物洗护预约平台

Java 微服务预约商城，配套独立的 Python AI 助手。用户可以查询洗护项目、价格和订单，准备预约摘要后确认提交；订单和库存等业务写入由 Java 服务负责。

> 本工程以一个开源 Spring Boot 单体项目作为业务底座，在其之上完成微服务拆分（8 个模块 / 5 个独立库）、
> Seata 跨库事务、RocketMQ 异步链路、库存分桶与幂等设计，并配套独立的 AI 助手服务。
> 底座提供的是基础业务模型，拆分方案与上述机制均为本项目实现。

## 项目结构

- `pet-wash-cloud/`：Spring Cloud Alibaba 微服务、用户端和运营端页面、接口文档及隔离演示材料。
- `python-ai/`：FastAPI 助手，使用 LangChain 处理模型交互和只读工具，使用 LangGraph 编排目录、订单、规则问答与预约准备流程。
- `docs/`：架构设计、接口文档、验证记录与运维说明。

## 技术栈

Java 侧：**JDK 17** + Spring Boot 2.7.3 + Spring Cloud 2021.0.5 + Spring Cloud Alibaba 2021.0.5.0，
配合 Nacos（注册与配置中心）、Gateway、OpenFeign、Seata AT、RocketMQ、Redis + Lua、MySQL 8。
AI 服务使用 FastAPI、Pydantic、HTTPX、LangChain 和 LangGraph。

服务模块（8 个）：

| 模块 | 职责 |
| --- | --- |
| `pet-gateway` | 统一入口、路由、JWT 鉴权与身份注入 |
| `pet-user` | 登录、用户资料、地址簿 |
| `pet-catalog` | 服务目录（洗护项目）、分类、详情缓存 |
| `pet-order` | 订单、购物车、优惠券、Seata 全局事务、延迟关单 |
| `pet-inventory` | 库存分桶扣减、预约时段容量 |
| `pet-seckill` | 秒杀发券（Redis 预热 + Lua 原子扣减 + 对账） |
| `pet-notification` | MQ 消费、通知日志、幂等消费 |
| `pet-report` | 营业统计与报表 |

## 接口文档

每个业务服务用 `knife4j-openapi3-spring-boot-starter` 4.5.0（底层 springdoc-openapi 1.7.0，javax 命名空间）独立提供文档页，服务启动后直接访问：

`${http://127.0.0.1}:8081/doc.html`（user）· 8082（catalog）· 8084（order）· 8085（inventory）· 8086（notification）· 8087（report）· 8089（seckill）

文档不做网关聚合：网关是 WebFlux，若混入 WebMVC 版 springdoc 会在启动阶段直接失败；各服务文档独立，排查时也能少跳一层。生产环境通过 `springdoc.api-docs.enabled=false` 关闭。

## 限流与熔断

- **网关**（`GatewaySentinelConfig`）：按路由 id 限流，`pet-order` 100 QPS，其余路由 200 QPS。限流响应统一成 `success / code / message` 结构，前端不必为 429 单独写一套解析。
- **订单入口**（`SentinelRuleConfig`）：`createOrder` 50 QPS、`payOrder` 80 QPS，并对 `createOrder` 配了异常比例熔断（50% 异常、10 秒短路），避免下游故障时线程池被重试占满。
- **Feign 降级**：`feign.sentinel.enabled=true` + 四个 `FallbackFactory`。降级实现区分异常类型——**4xx 原样抛出**（"项目不存在""券已使用"是业务结论），只有超时、连接失败、5xx 和熔断才转成 503。统一降级会把业务原因伪装成系统故障，排查时会被带偏方向。
- 规则在代码里初始化的原因：Dashboard 推送的规则默认只存客户端内存，应用重启即丢失。生产环境应接 Nacos 持久化数据源，代码版本作为本地兜底。Dashboard 地址 `127.0.0.1:8858`。

## JDK 17 说明

Spring Boot 2.7 官方支持 JDK 8 ~ 19，本工程在 JDK 17 上完成编译与单元测试回归。
编译级别在父 pom 的 `maven-compiler-plugin` 里用 `<release>17</release>` 显式锁定，不依赖 `maven.compiler.source` 这个 property —— 部分环境（含开发机）的 Maven `conf/settings.xml` 带一个 `activeByDefault` 的 jdk-1.8 profile，会把 property 覆盖成 1.8，结果是声明 JDK 17、实际产出 Java 8 字节码（class 版本 52）。插件 `<configuration>` 的优先级高于所有 profile property，写在这里才不受外部配置影响。

JDK 17 的强封装会拦截 Seata 与 RocketMQ 的反射调用，因此启动参数必须携带：

```
--add-opens java.base/java.lang=ALL-UNNAMED
--add-opens java.base/java.lang.reflect=ALL-UNNAMED
--add-opens java.base/java.util=ALL-UNNAMED
--add-opens java.base/java.nio=ALL-UNNAMED
--add-opens java.base/sun.nio.ch=ALL-UNNAMED
```

`pet-wash-cloud/start-all.sh` 已内置这些参数，手工 `java -jar` 启动时需要自行补上。

## 本地运行

Python AI 服务的安装、配置和启动步骤见 [`python-ai/README.md`](python-ai/README.md)。Java 微服务依赖 Nacos、MySQL、Redis、RocketMQ 和 Seata，配置及启动脚本位于 `pet-wash-cloud/`。

Nacos 中需要存在以下 dataId（`DEFAULT_GROUP`）：
`pet-common-dev.yml`（可选，公共配置）、`pet-gateway-dev.yml`、`pet-user-dev.yml`、
`pet-catalog-dev.yml`、`pet-order-dev.yml`、`pet-inventory-dev.yml`、
`pet-notification-dev.yml`、`pet-seckill-dev.yml`、`pet-report-dev.yml`。

请通过环境变量或本地未提交配置文件设置数据库、模型服务和地图密钥。仓库不包含本机密钥、日志、构建输出或隔离运行数据。
