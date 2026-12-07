# 宠物洗护 FastAPI 助手

FastAPI 提供聊天接口。聊天请求通过 LangGraph `StateGraph` 分流到目录、订单、规则问答、预约准备等业务节点；LangChain 通过阿里云百炼的 `qwen-plus` 做结构化意图识别和规则问答。模型调用失败时使用本地关键词和条款原文。Java 网关处理登录、本人订单、真实服务价格和预约提交。

图只编排聊天中的查询和预约草稿，不会连接数据库，也不直接提交预约。提交必须走单独的确认接口，由 Java 再校验价格、库存和时段。图没有持久化 checkpointer；多轮状态仍由进程内 `ConversationStore` 管理，服务重启后会清空。

本项目依赖版本以 `requirements.txt` 为准，当前锁定 LangChain `1.5.2`、LangGraph `1.2.24`、LangChain OpenAI 集成 `1.8.5`。独立的 `create_agent_catalog_demo.py` 是学习示例，不是 FastAPI 聊天请求的执行入口。

## 本地启动

```powershell
Set-Location 'D:\毕设\pet-wash\python-ai'
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
$env:PET_WASH_DEMO = 'true'
.\.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8010
```

打开 `http://127.0.0.1:8010/assistant` 体验聊天，或打开 `/docs` 调试接口。演示模式使用内置样例，账号 `demo-a` 或 `demo-b`，密码均为 `demo`。

1. 登录并问「我有哪些待付款订单？」
2. 问「150 元以内有哪些洗护套餐？」然后追问「第二个多少钱？」
3. 问「退款条件是什么？」并展开回答下的条款来源。
4. 问「帮我约第一个，到店，明天 15:00」。核对摘要并确认后，回到聊天查待付款订单。

## 联调 Java 项目

启动 Java 用户、订单和网关及其依赖后，在启动 FastAPI 的终端设置 `PET_WASH_DEMO=false`，再运行 Uvicorn。`PET_WASH_GATEWAY_URL` 默认是 `http://127.0.0.1:8080`，可按本机配置覆盖。联调使用 Java 项目的测试账号。

主站首页的「洗护助手」由 `frontend/server.py` 转发。它默认连接 FastAPI 的 `8014` 端口，也可以通过 `PET_WASH_ASSISTANT_URL` 指定地址。直接打开 FastAPI 的 `/assistant` 也可以独立使用。

`POST /auth/login` 转发登录表单到 `/api/user/login`。查单仅转发 Bearer Token 到 `/api/order/list`，默认取最近五笔。`GET /orders` 支持状态码 `1` 至 `7`。返回包含订单号、状态、下单时间和预约时间。

多轮请求要复用 `conversation_id`。未传入时服务会生成 ID，放在 `X-Conversation-Id` 响应头里。会话状态储存在单进程内存，闲置 30 分钟过期，服务重启后重新开始。

`POST /chat` 只准备预约摘要。`POST /chat/booking/confirm` 接收当前会话 ID 和摘要 ID，上门服务还要求提交联系方式。确认时复核价格和上架状态，使用同一摘要的固定请求 ID 调用 Java 下单。Java 进一步校验库存和预约时段容量。

`GET /health` 报告 FastAPI 进程状态和当前模式。订单接口返回 `401` 表示需要重新登录，`502` 表示上游连接或响应异常，`504` 表示请求上游超时。

在已有 PowerShell 窗口中重启服务前，可以用下面的命令从 Windows 用户环境刷新百炼密钥。`/health` 返回的 `intent_provider: dashscope` 表示该进程已配置模型。登录并 Authorize 后，可以向 `/chat` 提交「我约的那几单现在排到哪一步了？」验证自然语言查单。

```powershell
$env:PET_WASH_DASHSCOPE_API_KEY = [Environment]::GetEnvironmentVariable('PET_WASH_DASHSCOPE_API_KEY', 'User')
```

## 阅读顺序和测试

1. `model_intent.py` 中的结构化输出与 Pydantic 意图校验。
2. `web_assistant/catalog.py` 和 `gateway.py` 中的工具注册以及 HTTPX 请求。
3. `web_assistant/knowledge.py` 中的规则检索、生成和出处。
4. `web_assistant/conversations.py` 和 `web_assistant/booking.py` 中的会话状态、摘要与提交。

```powershell
.\.venv\Scripts\python.exe -m pytest -q
```
