"""下单接口压测：每个线程绑定一个 userId，避开「同用户并发」的 429。

用法：python bench2.py <并发数> <总请求数>
"""
import http.client
import sys
import threading
import time
from urllib.parse import urlencode

HOST, PORT = "127.0.0.1", 8084
BASE = "/order/create"

_lock = threading.Lock()
_local = threading.local()


def conn():
    c = getattr(_local, "c", None)
    if c is None:
        c = http.client.HTTPConnection(HOST, PORT, timeout=30)
        _local.c = c
    return c


def call(user_id, count=1):
    """发一次下单请求，返回 (状态码, 耗时ms)"""
    # 纳秒级时间戳 + 线程 id，保证同一毫秒内也不重复
    rid = "b%d-%d" % (time.time_ns(), threading.get_ident())
    path = BASE + "?" + urlencode({
        "dishId": 1, "count": count, "requestId": rid,
        "serviceType": 1,
        "appointmentTime": "2026-11-05 14:00",
        "contactName": "测试", "contactPhone": "13800138000",
        "address": "测试地址",
    })
    t0 = time.perf_counter()
    for _ in range(2):
        try:
            c = conn()
            c.request("POST", path, headers={"X-User-Id": str(user_id)})
            r = c.getresponse()
            r.read()
            return r.status, (time.perf_counter() - t0) * 1000
        except Exception:
            try:
                c.close()
            except Exception:
                pass
            _local.c = None
    return -1, (time.perf_counter() - t0) * 1000


def main(concurrency, total):
    # 预热：走一遍 Feign / Seata 客户端初始化
    for i in range(3):
        call(1 + i)

    results = []
    idx = {"v": 0}

    def worker(tid):
        uid = 1 + (tid % 20)          # 每线程固定一个用户，避免同用户锁冲突
        while True:
            with _lock:
                i = idx["v"]
                if i >= total:
                    return
                idx["v"] = i + 1
            code, ms = call(uid)
            with _lock:
                results.append((ms, code))

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(concurrency)]
    t0 = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - t0

    results.sort()
    ms = [r[0] for r in results]
    codes = {}
    for _, c in results:
        codes[c] = codes.get(c, 0) + 1

    n = len(ms)
    ok = codes.get(200, 0)
    p = lambda q: ms[min(int(n * q), n - 1)] if n else 0

    print("并发=%d  总请求=%d" % (concurrency, total))
    print("  墙钟 %.2fs   QPS %.1f   成功 %d (%.1f%%)" % (wall, n / wall if wall else 0, ok, ok * 100.0 / n if n else 0))
    print("  平均 %.0fms   P50 %.0fms   P95 %.0fms   P99 %.0fms   MAX %.0fms"
          % (sum(ms) / n if n else 0, p(0.5), p(0.95), p(0.99), ms[-1] if ms else 0))
    print("  状态码 " + "  ".join("%s=%d" % (k, v) for k, v in sorted(codes.items())))
    print()


if __name__ == "__main__":
    c = int(sys.argv[1]) if len(sys.argv) > 1 else 20
    t = int(sys.argv[2]) if len(sys.argv) > 2 else 100
    main(c, t)
