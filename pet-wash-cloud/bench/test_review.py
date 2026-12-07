# -*- coding: utf-8 -*-
"""端到端：造已完成订单 → 提交评价 → 查评价列表"""
import json
import time
import urllib.request
import urllib.error
import urllib.parse

BASE = "http://127.0.0.1:8090"
TOKEN = None


def call(method, path, body=None):
    headers = {"Content-Type": "application/json", "X-User-Id": "1"}
    if TOKEN:
        headers["Authorization"] = "Bearer " + TOKEN
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            raw = r.read().decode("utf-8", "replace")
            return r.status, (json.loads(raw) if raw.strip()[:1] in "{[" else raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw


# 1. 登录
st, d = call("POST", "/api/user/login?username=user_1&password=123456")
TOKEN = d["token"]
print("1. 登录 ok")

# 2. 下一单（dish 3，美容，服务类）
rid = "rv-%d" % int(time.time() * 1000)
q = ("/api/order/create?dishId=3&count=1&requestId=%s&serviceType=2"
     "&appointmentTime=2026-11-10T14:00&contactName=%s&contactPhone=13800000001&address=%s"
     % (rid, urllib.parse.quote("胡峻杰"), urllib.parse.quote("辽宁省大连市甘井子区软件园路1号")))
st, d = call("POST", q)
print("2. 下单 HTTP %s" % st)
order_id = d.get("orderId") or d.get("id") if isinstance(d, dict) else None
print("   订单 id =", order_id)

if not order_id:
    print("下单失败:", json.dumps(d, ensure_ascii=False)[:200])
    raise SystemExit

# 3. 支付
st, d = call("POST", "/api/order/%d/pay" % order_id)
print("3. 支付 HTTP %s %s" % (st, (d.get("message") if isinstance(d, dict) else "")))

# 4. 推进到已完成：待发货 -> 已发货 -> 派送中 -> 已完成
for action, label in [("ship", "发货"), ("deliver", "派送"), ("complete", "完成")]:
    st, d = call("POST", "/api/order/admin/%d/advance?action=%s" % (order_id, action))
    print("   %s HTTP %s %s" % (label, st, (d.get("message") if isinstance(d, dict) and not d.get("success") else "ok")))

# 5. 检查能否评价
st, d = call("GET", "/api/order/review/check?orderId=%d" % order_id)
print("5. 能否评价:", d)

# 6. 提交评价
st, d = call("POST", "/api/order/review", {"orderId": order_id, "rating": 5, "content": "猫粮颗粒很新鲜，主子很爱吃，发货也快", "anonymous": 0})
print("6. 提交评价 HTTP %s" % st)

# 7. 重复提交（应 409）
st, d = call("POST", "/api/order/review", {"orderId": order_id, "rating": 4, "content": "再评一次", "anonymous": 0})
print("7. 重复评价 HTTP %s %s" % (st, d.get("message") if isinstance(d, dict) else ""))

# 8. 查评价列表
st, d = call("GET", "/api/order/review/dish/3")
print("8. 商品3评价:", json.dumps(d, ensure_ascii=False)[:300])

# 9. 越权测试：用别人的订单（user_1 评 order 1 不属于他）
st, d = call("POST", "/api/order/review", {"orderId": 5457, "rating": 5, "content": "test", "anonymous": 0})
print("9. 评价他人订单 HTTP %s %s" % (st, d.get("message") if isinstance(d, dict) else ""))
