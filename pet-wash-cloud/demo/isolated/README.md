# 隔离验收与本机演示

此环境用于验证简历项目，不连接现有 `3306` MySQL、`6379` Redis 或日常 Nacos。
业务表由仓库中的建表 SQL 创建，目录由虚构样例初始化，不复制日常用户、订单及密钥。
只支持 Windows 本机。真实支付、资金退款与短信等渠道不在范围内。

## 准备

需要 JDK 17/21、Maven、Python 3.11+ 以及以下组件的本地解压目录：

| 组件 | 本机已验证版本 | 指定路径参数 |
| --- | --- | --- |
| MySQL | 8.0.30 | `--mysql`，目录内需有 `bin/mysqld.exe`、`bin/mysql.exe` |
| Redis | 7.2.5 Windows 本地构建 | `--redis`，目录内需有 `redis-server.exe`；仅本机演示 |
| Nacos | 2.2.0 | `--nacos`，目录内需有 `target/nacos-server.jar` 和 `conf/nacos-logback.xml` |
| Seata | 1.6.1 | `--seata`，目录内需有 `target/seata-server.jar` 和 `lib/` |
| RocketMQ | 5.3.2 | `--rocketmq`，目录内需有 `lib/` |

也可用 `PET_TEST_MYSQL_HOME`、`PET_TEST_REDIS_HOME`、`PET_TEST_NACOS_HOME`、
`PET_TEST_SEATA_HOME`、`PET_TEST_ROCKETMQ_HOME` 覆盖默认路径。
基础组件无需 Docker。启动器直接启动这些独立进程。

从项目根目录执行：

```powershell
Set-Location 'D:\毕设\pet-wash\python-ai'
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
Set-Location '..\pet-wash-cloud'
mvn -DskipTests package
```

若尚未创建虚拟环境，请使用已安装 Python 的完整路径或 Windows `py` 启动器执行
`-m venv .venv`，不要依赖本机一定存在 `python` 命令。

## 全新启动

每次从零验证使用新的运行目录，例如 `.isolated\acceptance-01`：

```powershell
& '..\python-ai\.venv\Scripts\python.exe' .\demo\isolated\stack.py start --runtime .\.isolated\acceptance-01
```

启动前检查所有目标端口未占用，随后创建全新 MySQL 数据目录及随机密码。
脚本按 Redis、Nacos、Seata、RocketMQ、八个 Java 服务、FastAPI、前端的依赖关系启动。
MySQL 实际先启动，以便初始化业务表和环境身份标记。
中文路径会映射为 `%LOCALAPPDATA%\PetWashIntegration-<摘要>` 目录联接，
实际数据仍在项目的 `.isolated` 内，脚本会验证联接的真实目标。

| 入口 | 地址 |
| --- | --- |
| 前端及 AI 页面 | `http://127.0.0.1:5500/`、`http://127.0.0.1:5500/assistant` |
| Java 网关 | `http://127.0.0.1:18080` |
| FastAPI 文档 | `http://127.0.0.1:18014/docs` |
| MySQL / Redis | `127.0.0.1:13306` / `127.0.0.1:16379` |
| Nacos / Seata | `18848` / `18091` |
| RocketMQ NameServer / Broker | `19876` / `20911` |

前端现有脚本固定使用 `5500`，所以该端口也必须空闲；启动器不会接管已有服务。
其他 Java 服务使用 `18081/18082/18084/18085/18086/18087/18089`。
隔离环境覆盖 Feign 连接超时为 2 秒、读取超时为 15 秒，用于容忍本机多进程的首次加载。
日常配置不变；这不是生产超时设置建议。超时仍按依赖不可用返回，不等于券已失效。
XXL 执行器为 `19999`。隔离验收直接向执行器派发测试任务，
没有部署调度中心，不把这项结果描述为“已验证 XXL 控制台定时调度”。

隔离环境不自动读取模型 Key，FastAPI 默认走本地意图回退与规则原文。
LangGraph 编排、LangChain 目录工具和真实 Java 请求仍执行；这不代表在线模型已验收。
如需验证在线模型，在自己的终端设置 `PET_WASH_DASHSCOPE_API_KEY` 后独立启动 FastAPI，
保持 `PET_WASH_GATEWAY_URL=http://127.0.0.1:18080`，不要把 Key 写入文件。

## 执行回归

```powershell
pwsh -File .\demo\verify-tests.ps1
pwsh -File .\demo\verify-java-booking.ps1 -RuntimePath .\.isolated\acceptance-01
& '..\python-ai\.venv\Scripts\python.exe' .\demo\isolated\verify.py --runtime .\.isolated\acceptance-01
```

按以上顺序串行执行。脚本会创建和取消订单、改变库存，不建议同时运行多个写入型回归。

第一条不写数据库。后两条先检查数据库身份，再创建专用测试账号、服务、订单和优惠券。
测试数据会保留，便于查证。请不要在非隔离库中手动照抄 SQL。
结果存于运行目录的 `verification.json`、`java-concurrency.log` 和 `logs/`。
日志和状态文件不会自动发布到外部。

`verify.py` 覆盖网关鉴权、订单归属、Seata 下单回滚、AI 只读查单及退款资格、
用户显式确认与重复确认、库存并发、XXL 补偿执行、RocketMQ 消费与消息补发、
Lua 抢券并发、重复预热和三组 Java 请求幂等场景。
`verify-java-booking.ps1` 额外覆盖时段容量、带券取消与退款、
退款失败跨库回滚、跨日营业统计和并发防超约。

执行 `verify.py` 后生成本机演示账号：

| 账号 | 密码 | 用途 |
| --- | --- | --- |
| `resume_user` | `PetWash2026!` | 顾客 |
| `resume_admin` | `PetWashAdmin2026!` | 后台 |

这些账号仅存在于隔离库，不能用于原来的开发库；也不要将其用于公网部署。

## 状态、恢复与停止

```powershell
& '..\python-ai\.venv\Scripts\python.exe' .\demo\isolated\stack.py status --runtime .\.isolated\acceptance-01
& '..\python-ai\.venv\Scripts\python.exe' .\demo\isolated\stack.py resume --runtime .\.isolated\acceptance-01
& '..\python-ai\.venv\Scripts\python.exe' .\demo\isolated\stack.py stop --runtime .\.isolated\acceptance-01
```

`resume` 保留原数据和密钥，并验证数据库标识。`stop` 校验进程创建时间，
只结束该次启动记录的进程树，不按端口随意杀进程。
`start` 拒绝覆盖已有运行目录；想验证全新初始化，请选新目录。
停止后数据仍保留，本脚本不提供递归删除或日常库重置操作。

## 已知边界

- 当前会话和预约摘要存在 FastAPI 单进程内存，重启会失效，不支持多 worker 共享会话。
- 当前知识库为本地条款关键词检索，没有向量库；不能描述为向量 RAG。
- 本地订单消息支持持久化补发；秒杀发券采用异步 MQ，极端进程崩溃仍需人工核查缺券。
  对账只记录差异，不能把数据库尚未落券直接当作丢失并自动补库存。
- 重复预热保留现有 Redis 余量；活动中修改总量不会自动覆盖余量，建议创建新活动。
- 本环境只绑定本机用途；不等同于生产安全加固、压测容量认证或公开部署验证。
