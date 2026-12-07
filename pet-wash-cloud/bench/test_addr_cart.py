# -*- coding: utf-8 -*-
"""地址簿 + 购物车 接口验证"""
import json
import urllib.request
import urllib.error

BASE = "http://127.0.0.1:8080"
TOKEN = None


def call(method, path, body=None):
    url = BASE + path
    data = None
    headers = {"Content-Type": "application/json"}
    if TOKEN:
        headers["Authorization"] = "Bearer " + TOKEN
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            raw = r.read().decode("utf-8", "replace")
            return r.status, (json.loads(raw) if raw.strip().startswith(("{", "[")) else raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw


def login():
    global TOKEN
    st, d = call("POST", "/api/user/login?username=user_1&password=123456")
    TOKEN = d["token"]
    print("登录 user_1 → token %d 字符" % len(TOKEN))


def show(title, st, d):
    print("\n【%s】HTTP %s" % (title, st))
    print(json.dumps(d, ensure_ascii=False, indent=2)[:700])


login()

# ---------- 地址簿 ----------
print("\n" + "=" * 60)
print("地址簿")
print("=" * 60)

st, d = call("DELETE", "/api/order/address/999")  # 清理用，忽略结果
st, d = call("GET", "/api/order/address/list")
show("初始列表", st, d)

addr1 = {"consignee": "胡峻杰", "phone": "18790850739", "province": "辽宁省",
         "city": "大连市", "district": "甘井子区", "detail": "软件园路 1 号 A 座 301", "label": 1}
st, d = call("POST", "/api/order/address", addr1)
show("新增①（应自动成为默认）", st, d)
id1 = d.get("id") if isinstance(d, dict) else None

addr2 = {"consignee": "张三", "phone": "13800000002", "province": "辽宁省",
         "city": "大连市", "district": "沙河口区", "detail": "黄河路 200 号 5 单元 502", "label": 2}
st, d = call("POST", "/api/order/address", addr2)
show("新增②（非默认）", st, d)
id2 = d.get("id") if isinstance(d, dict) else None

if id2:
    st, d = call("PUT", "/api/order/address/%d/default" % id2)
    show("把②设为默认", st, d)

st, d = call("GET", "/api/order/address/list")
print("\n【设默认后列表】HTTP %s" % st)
if isinstance(d, dict):
    for a in d.get("records", []):
        print("  id=%s %-6s %-12s 默认=%s" % (a["id"], a["consignee"], a.get("phone"), a["isDefault"]))

st, d = call("PUT", "/api/order/address/%d" % id1, {
    "consignee": "胡峻杰", "phone": "18790850739", "province": "辽宁省",
    "city": "大连市", "district": "甘井子区", "detail": "软件园路 1 号 A 座 302（改）", "label": 1})
show("修改①的地址内容", st, d)

# 越权测试：用不存在的 id 修改
st, d = call("PUT", "/api/order/address/999999", addr1)
show("越权/不存在 id 修改（应 404）", st, d)

# ---------- 购物车 ----------
print("\n" + "=" * 60)
print("购物车")
print("=" * 60)

st, d = call("POST", "/api/order/cart?dishId=1&quantity=2")
show("加购商品1 ×2", st, d)

st, d = call("POST", "/api/order/cart?dishId=1&quantity=1")
show("再加商品1 ×1（应累加为3，不新增行）", st, d)

st, d = call("POST", "/api/order/cart?dishId=3&quantity=1")
show("加购商品3 ×1", st, d)

st, d = call("GET", "/api/order/cart/list")
print("\n【购物车列表】HTTP %s" % st)
if isinstance(d, dict):
    for it in d.get("items", []):
        print("  条目id=%s 商品=%-22s 单价=%-8s ×%s 小计=%-8s 勾选=%s 失效=%s" % (
            it["id"], str(it.get("name"))[:20], it.get("price"), it["quantity"],
            it.get("subtotal"), it["checked"], it.get("invalid")))
    print("  种类=%s 总件数=%s 已选件数=%s 已选金额=%s" % (
        d.get("itemCount"), d.get("totalQuantity"), d.get("checkedCount"), d.get("checkedAmount")))

st, d = call("POST", "/api/order/cart?dishId=999999&quantity=1")
show("加购不存在的商品（应 404）", st, d)

st, d = call("POST", "/api/order/cart?dishId=1&quantity=200")
show("加购超量（应 400）", st, d)

# 取第一个条目 id
st, d = call("GET", "/api/order/cart/list")
first = d["items"][0] if isinstance(d, dict) and d.get("items") else None
if first:
    st, d = call("PUT", "/api/order/cart/%d?quantity=5" % first["id"])
    show("把条目改为 5 件", st, d)

    st, d = call("PUT", "/api/order/cart/%d/checked?checked=0" % first["id"])
    show("取消勾选", st, d)

    st, d = call("GET", "/api/order/cart/list")
    print("\n【取消勾选后合计】已选件数=%s 金额=%s" % (d.get("checkedCount"), d.get("checkedAmount")))

st, d = call("PUT", "/api/order/cart/check-all?checked=1")
show("全选", st, d)

st, d = call("GET", "/api/order/cart/list")
print("【全选后】已选件数=%s 金额=%s" % (d.get("checkedCount"), d.get("checkedAmount")))

# ---------- 并发加购（验证唯一索引+ON DUPLICATE KEY） ----------
print("\n" + "=" * 60)
print("并发加购 10 次同一商品（验证不会插出重复行）")
print("=" * 60)
import threading

results = []


def add_once():
    s, _ = call("POST", "/api/order/cart?dishId=2&quantity=1")
    results.append(s)


ts = [threading.Thread(target=add_once) for _ in range(10)]
for t in ts:
    t.start()
for t in ts:
    t.join()

st, d = call("GET", "/api/order/cart/list")
row = [it for it in d["items"] if it["dishId"] == 2]
print("HTTP 状态分布: %s" % {c: results.count(c) for c in set(results)})
if row:
    print("商品2 的购物车行数 = %d（必须是 1），数量 = %s（应为 10）" % (len(row), row[0]["quantity"]))
else:
    print("!! 未找到商品2 的条目")

# 清理
for it in d["items"]:
    call("DELETE", "/api/order/cart/%d" % it["id"])
print("\n已清空购物车")
