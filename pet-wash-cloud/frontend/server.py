#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
宠物洗护前端本地服务：静态页面 + /api 反向代理。

为什么需要这个脚本，而不是直接双击 index.html：
    网关（8080）没有配置 CORS，浏览器从 file:// 或别的端口发请求会被同源策略拦掉。
    这里让页面和接口都从 http://127.0.0.1:5500 提供：
        GET  /            -> 返回 index.html（同源）
        ANY  /api/xxx     -> 转发到 http://127.0.0.1:8080/api/xxx
    页面里全部用相对路径 /api/...，浏览器看到的就是同源请求，不存在预检。

用法：
    python server.py                # 默认 5500 端口，网关 8080
    PORT=5600 python server.py      # 换端口
    GATEWAY=http://127.0.0.1:8080 python server.py

依赖：只用标准库，无需 pip install。
"""

import json
import os
import sys
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from urllib import error as urlerror
from urllib import request as urlrequest
from urllib.parse import urlsplit

GATEWAY = os.environ.get("GATEWAY", "http://127.0.0.1:8080").rstrip("/")
ASSISTANT_URL = os.environ.get("PET_WASH_ASSISTANT_URL", "http://127.0.0.1:8014").rstrip("/")
PORT = int(os.environ.get("PORT", "5500"))
ROOT = os.path.dirname(os.path.abspath(__file__))

ASSISTANT_ROUTES = {
    "GET": {
        "/assistant",
        "/assistant/static/order-assistant.js",
        "/assistant/assets/site.css",
        "/assistant/assets/paw.svg",
        "/assistant/assets/auth-grooming.webp",
        "/health",
    },
    "POST": {"/chat", "/chat/booking/confirm", "/auth/login"},
}

# 这些头由本地服务自己算，不能原样透传，否则浏览器会收到两个 Content-Length
HOP_BY_HOP = {
    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
    "te", "trailers", "transfer-encoding", "upgrade", "content-length",
}


class Handler(SimpleHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=ROOT, **kwargs)

    def end_headers(self):
        """
        静态资源一律不缓存。

        这是开发服务器的必要设置，不是可选项：
        浏览器会按 Last-Modified 缓存 css/js，改完代码刷新页面却看到旧版，
        会让人误以为改动没生效 —— 之前加预约表单时就被这个坑过一次，
        页面上根本没有新表单，但服务端返回的内容明明是新的。

        加了 no-store 之后，浏览器每次都重新拉，改完刷新立刻生效。
        生产环境应该反过来（强缓存 + 文件名带 hash），这里只服务本地开发。
        """
        self.send_header("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0")
        self.send_header("Pragma", "no-cache")
        self.send_header("Expires", "0")
        super().end_headers()

    # ---- 路由分发 -------------------------------------------------
    def do_GET(self):
        if self._is_assistant("GET"):
            self._proxy("GET", upstream=ASSISTANT_URL)
        elif self._is_health():
            self._proxy_health()
        elif self._is_api():
            self._proxy("GET")
        else:
            super().do_GET()

    def do_HEAD(self):
        if self._is_assistant("GET"):
            self._proxy("GET", upstream=ASSISTANT_URL)
        elif self._is_api():
            self._proxy("HEAD")
        else:
            super().do_HEAD()

    def do_POST(self):
        if self._is_assistant("POST"):
            self._proxy("POST", upstream=ASSISTANT_URL)
        elif self._is_api():
            self._proxy("POST")
        else:
            self._method_not_allowed()

    def do_PUT(self):
        if self._is_api():
            self._proxy("PUT")
        else:
            self._method_not_allowed()

    def do_DELETE(self):
        if self._is_api():
            self._proxy("DELETE")
        else:
            self._method_not_allowed()

    def do_OPTIONS(self):
        # 同源请求不会触发预检；这里仍给一个宽松响应，方便用别的端口调试页面
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "token, content-type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
        self.send_header("Content-Length", "0")
        self.end_headers()

    # ---- 代理 -----------------------------------------------------
    def _is_api(self):
        return self.path.startswith("/api/")

    def _is_assistant(self, method):
        # 只转发助手页面和已知接口，主站仍走原来的 Java /api 路由。
        return urlsplit(self.path).path in ASSISTANT_ROUTES[method]

    def _is_health(self):
        """ /health/{port} -> 该服务根路径的 /health

        为什么不走网关：各服务的 HealthController 挂在根路径 /health，
        网关 StripPrefix 后是 /xxx/health，匹配不到（已知的路径不统一问题）。
        所以服务状态面板直接从本地服务转发到目标端口。
        """
        return self.path.startswith("/health/")

    def _proxy_health(self):
        """ /health/{port}[/{sub}] -> http://127.0.0.1:{port}/{sub}

        默认子路径是 health；秒杀服务的健康检查挂在 /seckill/health
        （类上是 @RequestMapping("/seckill")），所以调用方可以显式指定：
            /health/8089/seckill/health
        """
        parts = self.path.split("/")
        port = parts[2] if len(parts) > 2 else ""
        if not port.isdigit():
            payload = json.dumps(
                {"success": False, "code": 400, "message": "端口不合法"},
                ensure_ascii=False,
            ).encode("utf-8")
            self._write(400, {"Content-Type": "application/json; charset=utf-8"}, payload)
            return

        sub = "/".join(p for p in parts[3:] if p) or "health"
        target = "http://127.0.0.1:%s/%s" % (port, sub)
        req = urlrequest.Request(target, method="GET")
        try:
            with urlrequest.urlopen(req, timeout=5) as resp:
                payload = resp.read()
                self._write(resp.status, resp.headers, payload)
        except urlerror.HTTPError as e:
            self._write(e.code, e.headers, e.read())
        except Exception as e:
            payload = json.dumps(
                {"success": False, "code": 502, "message": "服务未启动（:%s）%s" % (port, e)},
                ensure_ascii=False,
            ).encode("utf-8")
            self._write(502, {"Content-Type": "application/json; charset=utf-8"}, payload)

    def _proxy(self, method, *, upstream=GATEWAY):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length > 0 else None

        target = upstream + self.path
        req = urlrequest.Request(target, data=body, method=method)

        # 只透传业务需要的头：鉴权 token、内容类型
        for name in ("token", "Content-Type", "Accept", "Authorization"):
            value = self.headers.get(name)
            if value:
                req.add_header(name, value)

        try:
            with urlrequest.urlopen(req, timeout=60) as resp:
                payload = resp.read()
                self._write(resp.status, resp.headers, payload)
        except urlerror.HTTPError as e:
            # 4xx / 5xx 也属于正常响应，原样回传，前端才看得到真实业务码
            payload = e.read()
            self._write(e.code, e.headers, payload)
        except Exception as e:  # 网关没起、连接被拒等
            msg = ("洗护助手暂未启动。" if upstream == ASSISTANT_URL
                   else "网关不可达（%s）：%s。请确认 bash start-all.sh 已执行。" % (GATEWAY, e))
            payload = json.dumps(
                {"success": False, "code": 502, "message": msg, "detail": msg}, ensure_ascii=False
            ).encode("utf-8")
            self._write(502, {"Content-Type": "application/json; charset=utf-8"}, payload)

    def _write(self, status, headers, payload):
        self.send_response(status)
        has_cors = False
        for key, value in headers.items():
            if key.lower() in HOP_BY_HOP:
                continue
            if key.lower() == "access-control-allow-origin":
                has_cors = True
            self.send_header(key, value)
        # 允许页面从别的源（例如预览面板的静态托管地址）访问本代理；
        # 页面本身仍优先走同源，这个头只是兜底。
        if not has_cors:
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Headers", "token, content-type")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(payload)

    def _method_not_allowed(self):
        payload = b'{"success":false,"code":405,"message":"static server only"}'
        self.send_response(405)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    # ---- 日志：只打一行，避免刷屏 --------------------------------
    def log_message(self, fmt, *args):
        sys.stderr.write("  %s\n" % (fmt % args))


def main():
    # 启动前探测一下网关，给出明确提示（不阻塞启动，方便先开页面后开服务）
    gateway_ok = False
    try:
        urlrequest.urlopen(GATEWAY + "/api/user/login", timeout=3)
    except urlerror.HTTPError:
        gateway_ok = True          # 有响应（哪怕是 401/405）就说明网关活着
    except Exception:
        gateway_ok = False

    print("=" * 62)
    print("  宠物洗护 · 微服务测试台")
    print("  页面地址: http://127.0.0.1:%d" % PORT)
    print("  网关地址: %s  (%s)" % (GATEWAY, "已连接" if gateway_ok else "未连通"))
    if not gateway_ok:
        print("  [WARN] 网关没起来，页面能打开但接口会返回 502")
        print("    先在另一个终端执行: bash start-all.sh")
    print("  停止: Ctrl+C")
    print("=" * 62)

    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n已停止")
        server.shutdown()


if __name__ == "__main__":
    main()
