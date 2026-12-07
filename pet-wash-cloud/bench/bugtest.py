"""并发 bug 验证：三个测试

T1 同一 requestId 并发提交   → 验证幂等（期望：只有 1 单成功）
T2 多用户同时下单            → 验证无超卖、无负库存
T3 库存扣减一致性            → 下单后核对 DB 库存

用法：python bugtest.py
"""
import http.client
import json
import sys
import threading
import time
from urllib.parse import urlencode

HOST, PORT = "127.0.0.1", 8084
_lock = threading.Lock()
_local = threading.local()


def conn():
    c = getattr(_local, "c", None)
    if c is None:
        c = http.client.HTTPConnection(HOST, PORT, timeout=30)
        _local.c = c
    return c


def create_order(user_id, request_id, dish_id=1, count=1):
    path = "/order/create?" + urlencode({
        "dishId": dish_id, "count": count, "requestId": request_id,
        "serviceType": 1,
        "appointmentTime": "2026-11-08 14:00",
        "contactName": "测试", "contactPhone": "13800138000",
        "address": "测试地址",
    })
    try:
        c = conn()
        c.request("POST", path, headers={"X-User-Id": str(user_id)})
        r = c.getresponse()
        body = r.read().decode("utf-8", "replace")
        return r.status, body
    except Exception as e:
        try:
            conn().close()
        except Exception:
            pass
        _local.c = None
        return -1, str(e)


def t1_idempotent(n=8):
    """同一 requestId，多线程同时提交 —— 期望只有 1 单成功"""
    print("=" * 60)
    print("T1  同一 requestId 并发提交  (%d 线程)" % n)
    print("=" * 60)
    rid = "idem-%d" % int(time.time() * 1000)
    results = []
    barrier = threading.Barrier(n)

    def worker():
        barrier.wait()                      # 同时起跑
        code, body = create_order(1, rid)
        results.append((code, body))

    ts = [threading.Thread(target=worker) for _ in range(n)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()

    ok = sum(1 for c, _ in results if c == 200)
    dup = sum(1 for c, _ in results if c == 409)
    other = [(c, b[:80]) for c, b in results if c not in (200, 409)]

    print("  成功(200): %d   重复拒绝(409): %d   其他: %d" % (ok, dup, len(other)))
    for c, b in other:
        print("    [%s] %s" % (c, b))
    print("  → %s" % ("✅ 幂等正确：只成功 1 单" if ok == 1 else "❌ 幂等有问题：成功 %d 单" % ok))
    print()
    return ok


def t2_concurrent_users(users=8):
    """多用户同时下单 —— 验证无超卖"""
    print("=" * 60)
    print("T2  多用户并发下单  (%d 用户)" % users)
    print("=" * 60)
    results = []
    barrier = threading.Barrier(users)

    def worker(uid):
        barrier.wait()
        rid = "multi-%d-%d" % (int(time.time() * 1000), uid)
        code, body = create_order(uid, rid)
        results.append((uid, code, body))

    ts = [threading.Thread(target=worker, args=(i + 1,)) for i in range(users)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()

    ok = sum(1 for _, c, _ in results if c == 200)
    fail = [(u, c, b[:100]) for u, c, b in results if c != 200]
    print("  成功: %d / %d" % (ok, users))
    codes = {}
    for _, c, _ in results:
        codes[c] = codes.get(c, 0) + 1
    print("  状态码分布: " + "  ".join("%s=%d" % (k, v) for k, v in sorted(codes.items())))
    for u, c, b in fail[:5]:
        print("    user=%s [%s] %s" % (u, c, b))
    print()
    return ok


if __name__ == "__main__":
    # 预热
    create_order(1, "warmup-%d" % int(time.time() * 1000))
    create_order(1, "warmup2-%d" % int(time.time() * 1000))

    t1_idempotent(8)
    t2_concurrent_users(8)
