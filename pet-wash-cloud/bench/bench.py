"""
下单接口压测脚本（无第三方依赖，只用标准库）。

用法：
    python bench.py <base_url> <并发数> <总请求数> [每次下单数量]

例：
    python bench.py http://127.0.0.1:8084 20 300 1

设计要点：
1. 每个线程复用一条 HTTP 长连接（http.client），不每请求新建 TCP；
   否则耗时里混进了三次握手，QPS 会被严重低估。
2. 每个请求生成唯一 requestId，避免撞上 orders.uk_number 唯一索引，
   同时顺手验证幂等在并发下不会误伤正常请求。
3. 连接被服务端 keep-alive 超时踢掉时重试一次，不算失败。
4. 前 5 个请求作为预热（触发 Feign/Seata 客户端初始化），不计入统计。
"""

import http.client
import sys
import threading
import time
from urllib.parse import urlencode, urlparse

_lock = threading.Lock()
_local = threading.local()


def _conn(host, port):
    c = getattr(_local, "conn", None)
    if c is None:
        c = http.client.HTTPConnection(host, port, timeout=30)
        _local.conn = c
    return c


def _call(host, port, path):
    """发一次请求，返回 (状态码, 耗时毫秒)。"""
    t0 = time.perf_counter()
    code = -1
    for _ in range(2):
        try:
            c = _conn(host, port)
            c.request("POST", path, headers={"X-User-Id": "1"})
            r = c.getresponse()
            r.read()
            code = r.status
            break
        except Exception:
            try:
                c.close()
            except Exception:
                pass
            _local.conn = None
            code = -1
    return code, (time.perf_counter() - t0) * 1000


def bench(base, concurrency, total, count):
    u = urlparse(base)
    host, port = u.hostname, u.port

    for i in range(5):
        rid = "warm%d-%d" % (int(time.time() * 1000), i)
        _call(host, port, "/order/create?" + urlencode(
            {"userId": 1 + (i % 20), "dishId": 1, "count": count, "requestId": rid, "serviceType": 1}))

    results = []
    idx = {"v": 0}

    def worker():
        while True:
            with _lock:
                i = idx["v"]
                if i >= total:
                    return
                idx["v"] = i + 1
            rid = "b%d-%d" % (int(time.time() * 1000), i)
            path = "/order/create?" + urlencode(
                {"userId": 1 + (i % 20), "dishId": 1, "count": count, "requestId": rid, "serviceType": 1})
            code, ms = _call(host, port, path)
            with _lock:
                results.append((ms, code))

    threads = [threading.Thread(target=worker) for _ in range(concurrency)]
    t0 = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - t0

    results.sort()
    ms_list = [r[0] for r in results]
    n = len(ms_list) or 1

    def pct(p):
        return ms_list[min(int(round(p / 100.0 * (n - 1))), n - 1)]

    codes = {}
    for _, c in results:
        codes[c] = codes.get(c, 0) + 1
    ok = codes.get(200, 0)

    print("%s  并发=%d  总请求=%d" % (base, concurrency, total))
    print("  墙钟 %.2fs   QPS %.1f   成功 %d (%.1f%%)"
          % (wall, ok / wall, ok, ok * 100.0 / n))
    print("  平均 %.1fms  P50 %.1fms  P95 %.1fms  P99 %.1fms  MAX %.1fms"
          % (sum(ms_list) / n, pct(50), pct(95), pct(99), ms_list[-1]))
    print("  状态码 " + "   ".join("%s=%d" % (k, v) for k, v in sorted(codes.items())))
    print()
    return codes


if __name__ == "__main__":
    bench(sys.argv[1], int(sys.argv[2]), int(sys.argv[3]),
          int(sys.argv[4]) if len(sys.argv) > 4 else 1)
