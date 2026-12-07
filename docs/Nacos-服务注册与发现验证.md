# Nacos 服务注册与发现 —— 功能验证记录

> 对应官方文档：**阿里云 Spring Cloud Alibaba 官网 → 用户指南 → Nacos → 快速开始**
> https://sca.aliyun.com/docs/2023/user-guide/nacos/quick-start/
>
> 验证时间：2026-10-16
> 工程路径：`D:\毕设\pet-wash\nacos-discovery-example`

---

## 一、快速开始整页覆盖情况

| 文档章节 | 状态 | 说明 |
|---|---|---|
| 安装 Nacos Server | ✅ | 本机已有 Nacos Server **2.2.0**（standalone 模式），8848 / 9848 端口在监听，控制台 `http://127.0.0.1:8848/nacos` 可访问 |
| 接入 Nacos 配置中心 | ✅ | 见 `docs\Nacos-配置中心验证.md`（18084 应用，自动注入 + 动态刷新均实测通过） |
| 接入 Nacos 服务注册与发现 | ✅ | 本文档，Provider 已注册到 Nacos |
| 服务消费（RestTemplate + Feign） | ✅ | 本文档，两种调用方式均返回预期结果 |

### 文档步骤逐条对照

**接入 Nacos 配置中心**

| # | 文档步骤 | 状态 | 落地位置 / 证据 |
|---|---|---|---|
| 1 | pom 引入 `spring-cloud-starter-alibaba-nacos-config` | ✅ | `nacos-config-example\pom.xml` |
| 2 | `application.yaml` 配置 `nacos.serverAddr` + `spring.config.import` | ✅ | `server-addr: 127.0.0.1:8848`；`nacos:nacos-config-example.properties?refreshEnabled=true` |
| 3 | 添加 Nacos 配置（dataId=`nacos-config-example.properties`，group=`DEFAULT_GROUP`） | ✅ | 已在 Nacos 发布 4 行配置 |
| 4 | `application.yaml` 加 `server.port: 18084` + `management...include: "*"` | ✅ | 已在文件中 |
| 5 | 启动应用（IDE / `mvn clean package` + `java -jar`） | ✅ | 打包启动，`Tomcat initialized with port(s): 18084` |
| 6 | 验证自动注入 `curl /nacos/bean` | ✅ | 返回 4 字段 JSON |
| 7 | 验证动态刷新（POST 改配置后重新 `curl /nacos/bean`） | ✅ | `group` 由 `GROUP` 变为 `DEFAULT_GROUP`，日志有 `Refresh keys changed` |

**接入 Nacos 服务注册与发现**

| # | 文档步骤 | 状态 | 落地位置 / 证据 |
|---|---|---|---|
| 1 | pom 引入 `spring-cloud-starter-alibaba-nacos-discovery` | ✅ | provider / consumer 两个模块 |
| 2 | `application.properties` 配 `discovery.server-addr=127.0.0.1:8848` | ✅ | 两个模块均已配置 |
| 3 | `@EnableDiscoveryClient` 开启注册发现 | ✅ | `NacosDiscoveryProviderApplication` |
| 4 | 提供者加 `spring.application.name=service-provider`、`server.port=18082` | ✅ | `provider\application.properties` |
| 5 | 启动提供者 | ✅ | `service-provider 192.168.56.1:18082 register finished` |
| 6 | 查询服务节点 `curl .../catalog/instances?serviceName=service-provider...` | ✅ | `{"count":1}`，`healthy: true` |
| 7 | 服务发现：pom 加 `spring-cloud-loadbalancer` | ✅ | consumer 模块依赖 |
| 8 | 服务发现：配置加 `ribbon.enabled=false` + `nacos.enabled=true` | ✅ | 已按文档逐字补齐（前者为本版本无效属性，见第七节说明） |
| 9 | 消费者加 `@LoadBalanced RestTemplate`、`@FeignClient(name="service-provider")`、TestController 注入 | ✅ | `NacosDiscoveryConsumerApplication` / `EchoService` / `TestController` |
| 10 | 消费者加 `spring.application.name=service-consumer`、`server.port=18083` | ✅ | `consumer\application.properties` |
| 11 | 启动消费者 | ✅ | `service-consumer 192.168.56.1:18083 register finished` |
| 12 | 验证 `curl /echo-rest/1234` | ✅ | `hello Nacos Discovery 1234` |
| 13 | 验证 `curl /echo-feign/12345` | ✅ | `hello Nacos Discovery 12345` |

> 文档中"BeanAutoRefreshConfigExample / ConfigListenerExample / DockingInterfaceExample / ValueAnnotationExample"
> 一行是对**四种配置获取方式**的举例说明（非必做步骤），本工程采用其中的 `@Value` 注解读取方式，
> 与文档"验证自动注入"的预期响应一致。

---

## 二、版本选择（必须与 Nacos 2.2.0 对齐）

| 组件 | 版本 |
|---|---|
| Nacos Server | **2.2.0**（standalone） |
| Spring Cloud Alibaba | **2021.0.5.0** |
| Spring Cloud | **2021.0.5** |
| Spring Boot | **2.7.3** |
| nacos-client | **2.2.0**（由 SCA 2021.0.5.0 传递引入，与服务端版本一致） |
| Java | 源码目标 **Java 8**（`java.version=8`，字节码 major 52） |
| Maven | 3.8.9 |

**Nacos 2.2.0 的官方版本对应关系**：Nacos Server 2.2.0 ↔ SCA 2021.0.5.0 ↔ Spring Cloud 2021.0.5 ↔
Spring Boot 2.6.13 / 2.7.x，JDK 8 起。

**踩过的坑（重要）**：最初误用了 SCA **2023.0.3.2**（对应 Spring Boot 3.2.x + JDK 17），
导致在 JDK 8 的 IDE 里无法运行。这是因为我查版本时看错了本地仓库 ——
Maven 实际使用的是 `D:\maven\apache-maven-3.8.9-bin\maven-repository`，
而 `C:\Users\hjj70\.m2\repository` 是另一个仓库（里面有 2023 那一代的 jar，容易误导）。
**结论：以 Nacos Server 版本为准选 SCA 版本，不要以本地仓库现有什么为准。**

---

## 三、工程结构

```
nacos-discovery-example/                     (父工程，packaging=pom)
├── pom.xml                                  统一管理版本
├── nacos-discovery-provider-example/        服务提供者 → service-provider : 18082
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/alibaba/nacos/example/provider/
│       │   ├── NacosDiscoveryProviderApplication.java   @SpringBootApplication + @EnableDiscoveryClient
│       │   └── EchoController.java                      GET /echo/{string}
│       └── resources/application.properties
└── nacos-discovery-consumer-example/        服务消费者 → service-consumer : 18083
    ├── pom.xml
    └── src/main/
        ├── java/com/alibaba/nacos/example/consumer/
        │   ├── NacosDiscoveryConsumerApplication.java   @EnableDiscoveryClient + @EnableFeignClients + @LoadBalanced RestTemplate
        │   ├── EchoService.java                         @FeignClient(name = "service-provider")
        │   └── TestController.java                      GET /echo-rest/{str}、/echo-feign/{str}
        └── resources/application.properties
```

### 提供者配置 `application.properties`

```properties
spring.application.name=service-provider
server.port=18082
spring.cloud.nacos.discovery.server-addr=127.0.0.1:8848
```

### 消费者配置 `application.properties`

```properties
spring.application.name=service-consumer
server.port=18083
spring.cloud.nacos.discovery.server-addr=127.0.0.1:8848

# 官方快速开始要求的两行负载均衡配置：
# 1) ribbon.enabled 是 Ribbon 时代的旧开关，Spring Cloud 2021.0.5 已移除 Ribbon，
#    该属性不再被识别（Spring Boot 会忽略未知属性），保留仅为与官方文档逐字一致；
# 2) nacos.enabled 是当前版本真正生效的开关，用于启用 SCA 的 NacosLoadBalancer。
spring.cloud.loadbalancer.ribbon.enabled=false
spring.cloud.loadbalancer.nacos.enabled=true
```

---

## 四、构建与启动

```bash
cd D:\毕设\pet-wash\nacos-discovery-example

# 1. 编译打包（父工程一次性构建两个模块）
mvn clean package -DskipTests
# → BUILD SUCCESS，产出两个可执行 fat jar

# 2. 启动提供者
cd nacos-discovery-provider-example
java -jar target\nacos-discovery-provider-example-1.0-SNAPSHOT.jar --server.port=18082

# 3. 启动消费者（另开一个终端）
cd ..\nacos-discovery-consumer-example
java -jar target\nacos-discovery-consumer-example-1.0-SNAPSHOT.jar --server.port=18083
```

> **注意**：`--server.port` 建议显式带上。若操作系统/IDE 中存在 `SERVER__PORT` 这类环境变量，
> Spring Boot 会把它当作 `server.port` 读取，优先级高于 `application.properties`，导致端口被顶掉。

---

## 五、验证结果（原始输出）

### 验证 1 · 查询服务节点

```bash
curl "http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=service-provider&clusterName=DEFAULT&pageSize=10&pageNo=1&namespaceId="
```

```json
{
  "list": [
    {
      "ip": "192.168.56.1",
      "port": 18082,
      "weight": 1.0,
      "healthy": true,
      "enabled": true,
      "ephemeral": true,
      "clusterName": "DEFAULT",
      "serviceName": "DEFAULT_GROUP@@service-provider",
      "metadata": {
        "preserved.register.source": "SPRING_CLOUD"
      },
      "instanceHeartBeatInterval": 5000,
      "instanceHeartBeatTimeOut": 15000,
      "ipDeleteTimeout": 30000
    }
  ],
  "count": 1
}
```

✅ 服务节点已成功注册，`healthy: true`，来源标记 `SPRING_CLOUD`，与文档响应结构一致。

服务列表接口（`/nacos/v1/ns/service/list`）返回：

```json
{"count":2,"doms":["service-provider","service-consumer"]}
```

### 验证 2 · 服务消费（RestTemplate + LoadBalancer）

```bash
curl http://127.0.0.1:18083/echo-rest/1234
```

```
hello Nacos Discovery 1234
```

✅ 消费者以 `http://service-provider/echo/1234` 发请求，由服务发现解析出真实地址，调用成功。

### 验证 3 · 服务消费（Feign）

```bash
curl http://127.0.0.1:18083/echo-feign/12345
```

```
hello Nacos Discovery 12345
```

✅ `@FeignClient(name = "service-provider")` 声明式调用成功。

### 附加 · 直连提供者自检

```bash
curl http://127.0.0.1:18082/echo/1234
→ hello Nacos Discovery 1234
```

---

## 六、启动日志证据

### 提供者 `provider-20261016.log`

```
13:51:13.320  Starting NacosDiscoveryProviderApplication v1.0-SNAPSHOT
13:51:17.251  Tomcat started on port(s): 18082 (http) with context path ''
13:51:21.878  nacos registry, DEFAULT_GROUP service-provider 192.168.56.1:18082 register finished
13:51:21.916  Started NacosDiscoveryProviderApplication in 10.507 seconds
```

### 消费者 `consumer-20261016.log`（补齐 ribbon 行后重启的日志）

```
13:55:49.473  Tomcat started on port(s): 18083 (http) with context path ''
13:55:51.009  nacos registry, DEFAULT_GROUP service-consumer 192.168.56.1:18083 register finished
13:55:51.026  Started NacosDiscoveryConsumerApplication in 5.916 seconds (JVM running for 6.397)
```

---

## 七、与文档不一致的地方（说明，不是问题）

1. **文档示例响应里 `"port": 1000` 是文档笔误**。实际注册端口就是应用端口 `18082`，本机验证结果也如此。
2. **`spring.cloud.loadbalancer.ribbon.enabled=false` 已按文档补上，但它是历史遗留的无效属性**。
   该属性属于 Ribbon 时代，Spring Cloud 2021.0.x 起 Ribbon 已被完全移除。
   实证方式：在本地仓库 `spring-cloud-commons-3.1.5.jar`、`spring-cloud-loadbalancer-3.1.5.jar`
   的全部 `.class` 字节码中检索 `spring.cloud.loadbalancer.ribbon.enabled`、`ribbon.enabled`、
   `RibbonLoadBalancer` 三个字符串，**命中数为 0**，说明该版本根本没有消费此属性的代码；
   Spring Boot 对未知属性只做忽略，因此该行留着无害、去掉也不影响功能。
   真正生效的是 `spring.cloud.loadbalancer.nacos.enabled=true`——已确认 SCA 2021.0.5.0 中存在
   `ConditionalOnLoadBalancerNacos` 与 `NacosLoadBalancer`，该开关用于启用 Nacos 自带的负载均衡器。
   本次补齐后已重新打包重启消费者并复验，三项接口仍全部 200 通过。
3. **父工程显式 import 了 `spring-cloud-dependencies:2021.0.5`**。
   Spring Cloud Alibaba 的 BOM 只保证管理 SCA 自身组件，OpenFeign / LoadBalancer 的版本
   显式引入官方 BOM 更稳妥（否则可能在构建时报 `'dependencies.dependency.version' ... is missing`）。
4. **消费者日志中偶有 LoadBalancer 缓存 / BeanPostProcessor 的 WARN 属正常现象**，
   不影响功能，Spring Cloud 官方示例同样会出现。

---

## 八、查询服务：怎么验证（Windows 实操）

文档"查询服务"这一步给的命令是：

```bash
curl http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=service-provider&clusterName=DEFAULT...
```

### 两个必须注意的坑（实测）

**坑 1：URL 必须是完整四个参数，少一个就 500。**
在 Nacos Server 2.2.0 上实测各参数组合：

| 参数组合 | HTTP 结果 |
|---|---|
| 只带 `serviceName` | **500** |
| `serviceName` + `clusterName` | **500** |
| `serviceName` + `pageSize` + `pageNo` | **500** |
| `serviceName` + `clusterName` + `pageSize` + `pageNo` | **200 ✅** |

`namespaceId` 可以留空（`namespaceId=`）或整个省略。

**坑 2：CMD 里 `&` 是命令分隔符。**
整条 URL 必须用**双引号**包起来，否则会被 CMD 拆成好几条命令，报 `'clusterName' 不是内部或外部命令`。

### 完整可用 URL

```
http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=service-provider&clusterName=DEFAULT&pageSize=10&pageNo=1&namespaceId=
```

### 四种验证方式（任选其一）

**方式 1 · 浏览器（最省事，截图最清晰）**
把上面整条 URL 粘到 Chrome / Edge 地址栏回车，直接看到 JSON。

**方式 2 · Git Bash**
```bash
curl "http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=service-provider&clusterName=DEFAULT&pageSize=10&pageNo=1&namespaceId="
```

**方式 3 · CMD**
```cmd
curl "http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=service-provider&clusterName=DEFAULT&pageSize=10&pageNo=1&namespaceId="
```

**方式 4 · PowerShell（必须写 `curl.exe`）**
```powershell
curl.exe "http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=service-provider&clusterName=DEFAULT&pageSize=10&pageNo=1&namespaceId="
```
> PowerShell 里 `curl` 是 `Invoke-WebRequest` 的**别名**（本机实测确认：`curl -> Alias | Invoke-WebRequest`），
> 不写 `.exe` 会走到别名上，参数语义完全不同、拿不到结果。本机 `curl.exe` 位于 `C:\WINDOWS\system32\curl.exe`。

### 更宽松的替代接口（只给一个参数即可）

如果只是想在命令行确认"服务注册上了"，`instance/list` 比 `catalog/instances` 宽松得多：

```bash
curl "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=service-provider"
```

### 判定标准：看这些字段

| 字段 | 期望值 | 含义 |
|---|---|---|
| `count` | ≥ 1 | 该服务下的实例数 |
| `ip` / `port` | `192.168.56.1` / `18082` | 真实注册的地址与端口 |
| `healthy` | `true` | 心跳正常（间隔 5s，超时 15s） |
| `enabled` | `true` | 实例未被下线 |
| `ephemeral` | `true` | 临时实例（Spring Cloud 默认，应用停止后自动摘除） |
| `serviceName` | `DEFAULT_GROUP@@service-provider` | 格式为 `分组@@服务名` |
| `metadata.preserved.register.source` | `SPRING_CLOUD` | 由 Spring Cloud 客户端注册，说明注册链路正常 |

### 附：最直观的方式（Nacos 控制台）

`http://127.0.0.1:8848/nacos` → 用 `nacos / nacos` 登录 → 左侧 **服务管理 → 服务列表**，
可看到 `service-provider`、`service-consumer`；点 **详情** 查看实例 IP:端口与健康状态。

本机当前实测状态：

```json
{"count":2,"doms":["service-provider","service-consumer"]}
```

### ⚠️ 你自己的业务服务 `pet-server` 现在查不到

8083 端口是开着的（IDE 里跑着 `pet-server`），但它**不会出现在服务列表里**，因为
`pet-server\src\main\resources\application.yml` 中还没有这两个配置：

```yaml
spring:
  application:
    name: pet-server
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
```

启动日志已印证：

```
WARN c.a.c.n.registry.NacosServiceRegistry : No service to register for nacos client...
```

补上后重启，把命令里的服务名换成自己的即可验证：

```bash
curl "http://127.0.0.1:8848/nacos/v1/ns/catalog/instances?serviceName=pet-server&clusterName=DEFAULT&pageSize=10&pageNo=1&namespaceId="
```

---

## 九、如何停止服务

```bash
# 查看 Java 进程
jps -l

# 按端口结束（管理员权限）
netstat -ano | findstr :18082
taskkill /PID <PID> /F
```

---

## 十、下一步建议

服务注册与发现这一节的原理可以直接迁移到毕设里：

- `service-provider` / `service-consumer` 的角色，对应宠物洗护系统的 **服务间调用**（如 order → catalog 查服务项目价格、order → inventory 扣库存）。
- `@FeignClient(name = "...")` 就是拆服务后各微服务之间调用的标准写法，服务名即 `spring.application.name`。
- **若毕设主体延续 `pet-take-out`（Spring Boot 2.7.x + JDK 8），请统一使用本文档的版本组合
  （Boot 2.7.3 + Spring Cloud 2021.0.5 + SCA 2021.0.5.0）**，不要混用 2023.x 那一代。
