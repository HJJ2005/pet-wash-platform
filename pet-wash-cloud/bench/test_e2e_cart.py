# -*- coding: utf-8 -*-
import urllib.parse
"""端到端：加购 → 取默认地址 → 下单 → 清购物车"""
import json
import time
import urllib.request
import urllib.error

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
print("1. 登录 → ok")

# 2. 加购（先清空）
st, d = call("GET", "/api/order/cart/list")
for it in d.get("items", []):
    call("DELETE", "/api/order/cart/%d" % it["id"])

st, d = call("POST", "/api/order/cart?dishId=1&quantity=2")
cartId = d["id"]
print("2. 加购商品1 ×2 → cartId=%s 数量=%s" % (cartId, d["quantity"]))

# 3. 取默认地址
st, d = call("GET", "/api/order/address/default")
addr = d
print("3. 默认地址 → %s %s｜%s" % (addr["consignee"], addr["phone"], addr.get("detail")))

# 4. 下单（参数与前端 submitOrder 完全一致）
rid = "e2e-%d" % int(time.time() * 1000)
q = ("/api/order/create?dishId=1&count=2&requestId=%s&serviceType=1"
     "&appointmentTime=2026-11-05T14:00&contactName=%s&contactPhone=%s&address=%s" % (
         rid, urllib.parse.quote(addr["consignee"]), addr["phone"],
         urllib.parse.quote(addr.get("fullAddress") or addr["detail"])))
st, d = call("POST", q)
print("4. 下单 → HTTP %s %s" % (st, json.dumps(d, ensure_ascii=False)[:200]))

ok = (st == 200)
if ok:
    # 5. 清购物车（前端下单成功后会调这个）
    st2, _ = call("DELETE", "/api/order/cart/dish/1")
    st3, d3 = call("GET", "/api/order/cart/list")
    print("5. 清购物车 → HTTP %s，剩余条目 %s 件" % (st2, len(d3.get("items", []))))
    print("\n端到端闭环 ✅")

# 6. 顺便验证：重复 requestId 会被挡住
if ok:
    st, d = call("POST", q)
    print("6. 用同一 requestId 再下单 → HTTP %s %s" % (st, (d.get("message") if isinstance(d, dict) else d)))
