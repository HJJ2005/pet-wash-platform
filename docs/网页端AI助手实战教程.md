# 毛孩洗护网页端 AI 助手实战

练习目标是在「我的订单」页输入「我预约的服务到哪一步了？」，浏览器复用网站登录态，并显示当前账号的订单状态。现有 FastAPI 已调用百炼进行意图识别，所以这一节用项目里的 HTML、CSS、JavaScript 和 Python 就能完成。

## 1. 先确认现有接口

| 服务 | 地址 | 职责 |
| --- | --- | --- |
| 顾客端 | `http://127.0.0.1:5500/orders.html` | 网站登录和助手界面 |
| FastAPI | `http://127.0.0.1:8012/docs` | `POST /chat` 识别意图、组织答案 |
| Java 网关 | `http://127.0.0.1:8080` | 校验身份、查询本人订单 |

1. 打开 `http://127.0.0.1:8012/health`，确认 `mode` 为 `java`，`intent_provider` 为 `dashscope`。`8010` 是之前的演示实例。
2. 在 `8012/docs` 用 `POST /auth/login` 登录 Java 测试账号。在 **Authorize** 里粘贴返回的 `token`，随后测试 `POST /chat`。
3. 提交下面的请求体。看到 `intent: "orders"`，且 `answer` 显示订单摘要或「没有查到符合条件的订单」，接口就通了。

```json
{"message": "我预约的服务到哪一步了？"}
```

网页联调用网站原有登录页面。Swagger 登录只用于这一节单独测试接口。

## 2. 在本地前端代理添加一条路由

网页地址使用 `5500`，FastAPI 使用 `8012`，端口不同会形成跨域请求。让网页请求自己的 `/api/ai/chat`，现有前端代理负责转发。

```text
浏览器 POST /api/ai/chat（5500）
  → 前端 server.py 转发 POST /chat（8012）
  → FastAPI 调用百炼获取意图
  → 查单时 FastAPI 携带用户令牌请求 Java 网关（8080）
  → Java 按登录身份取订单
  → FastAPI 返回 answer，浏览器显示文字
```

打开 `D:\毕设\pet-wash\pet-wash-cloud\frontend\server.py`。在 `PORT` 常量附近添加：

```python
AI_CHAT_URL = "http://127.0.0.1:8012/chat"
```

替换 `Handler` 的 `do_POST`。将助手地址放在通用 `/api/` 分支之前，因为它也以 `/api/` 开头。

```python
    def do_POST(self):
        if self.path == "/api/ai/chat":
            self._proxy("POST", target=AI_CHAT_URL)
        elif self._is_api():
            self._proxy("POST")
        else:
            self._method_not_allowed()
```

让同一个 `_proxy` 支持传入自定义目标。修改签名和原来赋值给 `target` 的一行，其余代码保留。

```python
    def _proxy(self, method, *, target=None):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length > 0 else None

        if target is None:
            target = GATEWAY + self.path
        req = urlrequest.Request(target, data=body, method=method)
```

现有 `_proxy` 已透传 `Authorization` 和 `Content-Type`。错误排查时，在现有 `except Exception as e:` 分支中把 `msg` 的赋值替换为以下代码，让 FastAPI 断开时的错误提示指向正确的服务。

```python
            if target == AI_CHAT_URL:
                msg = "FastAPI 助手不可达，请检查本机 8012 端口。"
            else:
                msg = "网关不可达（%s）：%s。" % (GATEWAY, e)
```

保存后重启正在运行 `server.py` 的前端进程，让新路由生效。本机可用下面的命令启动。已有前端进程占用 `5500` 时，先在原终端停止它。

```powershell
Set-Location 'D:\毕设\pet-wash\pet-wash-cloud\frontend'
& 'D:\毕设\pet-wash\python-ai\.venv\Scripts\python.exe' .\server.py
```

## 3. 在订单页添加表单

打开 `D:\毕设\pet-wash\pet-wash-cloud\frontend\orders.html`。把下面的区域加在 `orderPager` 后面，保留原有订单节点和 ID。

```html
<section class="order-assistant" aria-labelledby="orderAssistantTitle">
  <h2 id="orderAssistantTitle">订单助手</h2>
  <form id="orderAssistantForm">
    <div class="field">
      <label for="orderAssistantMessage">你想查什么？</label>
      <input id="orderAssistantMessage" maxlength="300" required
             placeholder="例如：我预约的服务到哪一步了？">
    </div>
    <button type="submit" class="btn btn-primary">发送</button>
    <a id="orderAssistantLogin" href="auth.html?next=orders" class="btn btn-ghost" hidden>去登录</a>
  </form>
  <p id="orderAssistantAnswer" role="status"></p>
</section>
```

在页面底部现有的 `assets/site.js` 引用后面，加一行：

```html
<script src="assets/order-assistant.js"></script>
```

把样式加到共享的 `assets/site.css`，让空答案区不占空间，并保留订单回复中的换行。

```css
.order-assistant {
  margin-block-start: var(--space-32);
  padding-block-start: var(--space-24);
  border-top: var(--border);
}
.order-assistant h2 {
  margin: 0 0 var(--space-16);
  font-size: var(--fs-20);
}
.order-assistant [hidden] {
  display: none;
}
#orderAssistantAnswer {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
#orderAssistantAnswer:empty {
  display: none;
}
```

## 4. 用网站令牌调用助手

在 `D:\毕设\pet-wash\pet-wash-cloud\frontend\assets` 新建 `order-assistant.js`。

```javascript
const form = document.getElementById("orderAssistantForm");
const input = document.getElementById("orderAssistantMessage");
const answer = document.getElementById("orderAssistantAnswer");
const loginLink = document.getElementById("orderAssistantLogin");
const submitButton = form.querySelector('button[type="submit"]');

function showLogin(message) {
  answer.textContent = message;
  loginLink.hidden = false;
}

document.addEventListener("click", (event) => {
  if (event.target.closest("#btnLogout")) {
    input.value = "";
    answer.textContent = "";
    loginLink.hidden = true;
  }
});

form.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (submitButton.disabled) return;

  loginLink.hidden = true;
  const message = input.value.trim();
  if (!message) {
    answer.textContent = "请输入你要查询的问题。";
    input.focus();
    return;
  }

  const token = localStorage.getItem("pw_token");
  if (!token) {
    showLogin("登录后可以查询自己的预约和订单。");
    return;
  }

  submitButton.disabled = true;
  answer.textContent = "正在查询…";

  try {
    const response = await fetch("/api/ai/chat", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ message }),
    });

    if (localStorage.getItem("pw_token") !== token) return;

    if (response.status === 401) {
      for (const key of ["pw_token", "pw_user", "pw_uid"]) {
        localStorage.removeItem(key);
      }
      showLogin("登录已失效，请重新登录后查询。");
      return;
    }
    if (response.status === 422) {
      answer.textContent = "请输入 1 到 300 个字符。";
      return;
    }
    if (!response.ok) {
      answer.textContent = "助手暂时无法完成查询，请稍后重试。";
      return;
    }

    const result = await response.json();
    if (localStorage.getItem("pw_token") !== token) return;
    answer.textContent = typeof result.answer === "string"
      ? result.answer
      : "这次没有收到有效回答，请重试。";
  } catch {
    if (localStorage.getItem("pw_token") === token) {
      answer.textContent = "网络连接失败，请检查服务是否运行。";
    }
  } finally {
    submitButton.disabled = false;
  }
});
```

这一段有三个值得看懂的地方。

- `pw_token` 是项目现有登录代码保存的用户令牌。浏览器通过 `Authorization: Bearer …` 把令牌传给 FastAPI，FastAPI 将它转发给 Java。请求体只放 `message`。查单身份由 Java 确认。
- 百炼 API Key 由 FastAPI 从环境变量读取。网页只使用用户令牌，模型请求只包含用户输入和分类指令。
- `fetch()` 收到 `401`、`422`、`502` 等 HTTP 响应后仍会返回 `Response`，所以要检查状态。`textContent` 把返回值按文字显示，配合 `white-space: pre-wrap` 保留换行。

## 5. 在浏览器验收

打开 `http://127.0.0.1:5500/orders.html`，开发者工具切到 **Network**，筛选 `api/ai/chat`。

| 场景 | 预期 |
| --- | --- |
| 未登录，发送「查我的订单」 | 显示「去登录」。登录后回到订单页。 |
| 已登录，发送「我预约的服务到哪一步了？」 | 网络面板有一个 `POST /api/ai/chat`，状态 `200`。页面显示本人订单或空结果。 |
| 换另一个测试账号 | 结果跟随该账号。用两个订单不同的账号验证。 |
| 登录令牌过期后查单 | 接口返回 `401`，助手清理旧令牌并提示重新登录。 |
| 点击页面的「退出」 | 清空已显示的订单回答和输入内容。 |
| 请求尚未结束 | 发送按钮禁用，回答区显示「正在查询…」。 |
| 关闭 FastAPI 后查询 | `5500` 的代理返回 `502`，页面显示稍后重试。服务恢复后可以重新发送。 |

如果收到 `404`，先看请求地址是不是 `5500/api/ai/chat`，然后确认改过的 `server.py` 已重启、助手路由在通用路由前面。收到 `502` 先查 `8012/health`，再查 `8080` 网关。若问法经常被判成 `unknown`，在 Swagger 里用同一句话测试，比较 `8012` 接口和网页行为。

这个练习使用项目的本地开发代理。部署对外服务时，可把同一路径迁移到 Java Gateway，并在调用模型前完成身份验证与限流。第一版助手保留只读查单。
