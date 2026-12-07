# Nacos 配置中心 · 功能验证记录

- 验证日期：2026-10-16
- 验证对象：`D:\毕设\pet-wash\nacos-config-example`
- 参考章节：注册配置中心 → Nacos 配置管理示例

## 一、环境

| 组件 | 地址 / 版本 | 状态 |
|---|---|---|
| Nacos Server | 127.0.0.1:8848（含 gRPC 9848） | 运行中，健康检查返回 `OK` |
| 示例应用 | 127.0.0.1:18084 | 运行中 |
| JDK | Eclipse Temurin 21.0.10 | 可用 |
| Maven | Apache Maven 3.8.9 | 可用 |

## 二、本次改动

1. `src/main/java/com/alibaba/nacos/example/controller/NacosConfigController.java`
   - 原实现：`/nacos/bean` 返回拼接字符串 `serverAddr=... prefix=... group=... namespace=...`
   - 现实现：返回 `LinkedHashMap`，由 Spring 序列化为 JSON，字段顺序 `serverAddr → prefix → namespace → group`，与预期响应体一致
   - `@RestController`、`@RefreshScope`、4 个 `@Value` 注入保持不变

2. `src/main/resources/application.yml` 无需改动，已满足配置加载要求：
   - `server.port: 18084`
   - `management.endpoints.web.exposure.include: "*"`
   - `spring.cloud.nacos.server-addr: 127.0.0.1:8848`
   - `spring.config.import: nacos:nacos-config-example.properties?refreshEnabled=true`

3. Nacos 侧配置：`dataId=nacos-config-example.properties`，`group=DEFAULT_GROUP`，命名空间 `public`

## 三、启动方式

```bash
cd D:\毕设\pet-wash\nacos-config-example
mvn clean package -DskipTests
java -jar target\nacos-config-example-1.0-SNAPSHOT.jar --server.port=18084
```

> 注意：必须显式带 `--server.port=18084`。若当前终端环境存在 `SERVER__PORT` 变量，Spring Boot 会把它当作 `server.port` 读走，导致端口不是 18084。命令行参数优先级高于环境变量，可稳定覆盖。

打包结果：`BUILD SUCCESS`，产物 `target\nacos-config-example-1.0-SNAPSHOT.jar`。

## 四、步骤 1 · 验证自动注入 ✅

请求：

```bash
curl http://127.0.0.1:18084/nacos/bean
```

响应（HTTP 200）：

```json
{
  "serverAddr": "127.0.0.1:8848",
  "prefix": "PREFIX",
  "namespace": "NAMESPACE",
  "group": "GROUP"
}
```

结论：应用启动时从 Nacos 配置中心拉取到配置并完成 `@Value` 自动注入，与预期一致。

## 五、步骤 2 · 验证动态刷新 ✅

刷新 Nacos 配置（把 `group` 改成 `DEFAULT_GROUP`）：

```bash
curl -X POST "http://127.0.0.1:8848/nacos/v1/cs/configs?dataId=nacos-config-example.properties&group=DEFAULT_GROUP&content=spring.cloud.nacos.config.serveraddr=127.0.0.1:8848%0Aspring.cloud.nacos.config.prefix=PREFIX%0Aspring.cloud.nacos.config.group=DEFAULT_GROUP%0Aspring.cloud.nacos.config.namespace=NAMESPACE"
```

再次请求：

```bash
curl http://127.0.0.1:18084/nacos/bean
```

响应（HTTP 200）：

```json
{
  "serverAddr": "127.0.0.1:8848",
  "prefix": "PREFIX",
  "namespace": "NAMESPACE",
  "group": "DEFAULT_GROUP"
}
```

结论：全程未重启应用，`group` 由 `GROUP` 变为 `DEFAULT_GROUP`，说明 `@RefreshScope` + `refreshEnabled=true` 的动态刷新链路正常。

## 六、日志证据（run-verify-20261016.log）

```
13:26:11.228  [Nacos Config] Load config[dataId=nacos-config-example.properties, group=DEFAULT_GROUP] success
13:26:12.817  Tomcat initialized with port(s): 18084 (http)
13:26:14.090  Tomcat started on port(s): 18084 (http) with context path ''
13:26:14.127  Started NacosConfigApplication in 5.086 seconds
13:26:14.306  [Nacos Config] Listening config: dataId=nacos-config-example.properties, group=DEFAULT_GROUP
13:26:37.995  Initializing Spring DispatcherServlet 'dispatcherServlet'      ← 步骤 1 请求
13:26:45.085  [Nacos Config] Load config[dataId=nacos-config-example.properties, group=DEFAULT_GROUP] success
13:26:45.302  RefreshEventListener : Refresh keys changed: [spring.cloud.nacos.config.group]   ← 动态刷新生效
```

## 七、遗留提醒

- `application.yml` 用的是 `spring.cloud.nacos.server-addr`，配置中心场景更规范的写法是 `spring.cloud.nacos.config.server-addr`。当前能连通是因为默认值恰好也是 `127.0.0.1:8848`，建议后续统一。
- 业务工程 `pet-take-out` 的 `application.yml` 里也 import 了这个示例 dataId，迁移配置时应换成业务自己的 dataId（如 `pet-server-dev.yml`），避免示例配置污染业务配置。
