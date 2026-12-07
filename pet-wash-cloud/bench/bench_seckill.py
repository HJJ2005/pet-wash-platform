# -*- coding: utf-8 -*-
"""
秒杀接口压测脚本（标准库实现，无第三方依赖）。

设计要点（为什么这么写）：

1. **每个请求用不同 userId**
   秒杀有「一人一单」限制，同一个 userId 第二次请求会被 Lua 直接挡掉（返回 -1）。
   如果压测复用 userId，测出来的 QPS 全是「被拦下」的极快路径，
   完全反映不了真实的扣减+发消息开销。所以每个线程从 userId 池里领唯一 ID。

2. **每线程复用一条 TCP 长连接**
   每次新建连接会把三次握手算进耗时，QPS 严重低估。

3. **所有线程先准备好，再统一放行**
   模拟「秒杀开始瞬间」的脉冲流量，而不是慢慢爬坡。

4. **统计分位数（P50/P95/P99）而不是只看平均**
   平均延迟会把长尾掩盖掉，秒杀场景 P99 才是用户真实感受。

5. **区分成功 / 售罄 / 已抢过 / 限流**
   只有明确知道每类返回多少，才能判断测的是不是「有效负载」。

用法：
    python bench_seckill.py <host> <port> <couponId> <并发线程> <每线程请求数> [起始userId]
"""

import http.client
import statistics
import sys
import threading
import time
from collections import Counter

_lock = threading.Lock()
_local = threading.local()

# ---------------- 全局统计 ----------------
results = []          # [(状态码, 耗时毫秒)]
start_barrier = None  # 统一发令枪


def _conn(host, port):
    """每线程一条长连接，复用 TCP。"""
    c = getattr(_local, "conn", None)
    if c is None:
        c = http.client.HTTPConnection(host, port, timeout=30)
        _local.conn = c
    return c


def _seckill(host, port, path, uid):
    """发一次抢券请求，返回 (HTTP状态码, 耗时毫秒, 响应体前120字符)。"""
    t0 = time.perf_counter()
    code = -1
    body = ""
    for attempt in range(2):
        try:
            c = _conn(host, port)
            c.request("POST", path, headers={"X-User-Id": str(uid)})
            r = c.getresponse()
            body = r.read().decode("utf-8", "replace")
            code = r.status
            break
        except Exception:
            # keep-alive 被服务端踢掉：重建连接重试一次，不计为失败
            _local.conn = None
            if attempt == 1:
                code = -2
    return code, (time.perf_counter() - t0) * 1000, body


def worker(host, port, coupon_id, per_thread, uid_start, tid):
    path = "/seckill/%d" % coupon_id
    # 每个线程分到一段连续的 userId，互不重叠
    base = uid_start + tid * per_thread

    start_barrier.wait()   # 统一发令，制造秒杀脉冲

    local = []
    for i in range(per_thread):
        uid = base + i
        code, ms, body = _seckill(host, port, path, uid)
        local.append((code, ms, body))

    with _lock:
        results.extend(local)


def main():
    if len(sys.argv) < 6:
        print(__doc__)
        sys.exit(1)

    host = sys.argv[1]
    port = int(sys.argv[2])
    coupon_id = int(sys.argv[3])
    threads = int(sys.argv[4])
    per_thread = int(sys.argv[5])
    uid_start = int(sys.argv[6]) if len(sys.argv) > 6 else 9000000

    total = threads * per_thread

    global start_barrier
    start_barrier = threading.Barrier(threads)

    print("=" * 62)
    print("秒杀压测")
    print("=" * 62)
    print("目标      : http://%s:%d/seckill/%d" % (host, port, coupon_id))
    print("并发线程  : %d" % threads)
    print("每线程请求: %d" % per_thread)
    print("总请求数  : %d" % total)
    print("userId区间: %d ~ %d" % (uid_start, uid_start + total - 1))
    print("-" * 62)

    t0 = time.perf_counter()
    ts = [threading.Thread(target=worker,
                           args=(host, port, coupon_id, per_thread, uid_start, i))
          for i in range(threads)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    elapsed = time.perf_counter() - t0

    # ---------------- 统计 ----------------
    codes = Counter(r[0] for r in results)
    lat = sorted(r[1] for r in results)

    def pct(p):
        if not lat:
            return 0.0
        idx = min(len(lat) - 1, int(len(lat) * p / 100))
        return lat[idx]

    qps = len(results) / elapsed if elapsed > 0 else 0

    print("\n【耗时】总 %.2f 秒" % elapsed)
    print("【吞吐】QPS = %.1f（总请求 %d / %.2f s）" % (qps, len(results), elapsed))
    print("\n【HTTP 状态码分布】")
    label = {
        200: "抢购成功",
        409: "已抢过 / 冲突",
        429: "被限流",
        503: "已售罄",
        500: "服务端错误",
        -2: "连接失败",
    }
    for code, cnt in sorted(codes.items(), key=lambda x: -x[1]):
        print("  %-4s %-14s %6d 次  (%.1f%%)"
              % (code, label.get(code, ""), cnt, cnt * 100.0 / len(results)))

    print("\n【延迟（毫秒）】")
    print("  平均 %.1f | P50 %.1f | P95 %.1f | P99 %.1f | 最大 %.1f"
          % (statistics.mean(lat), pct(50), pct(95), pct(99), lat[-1] if lat else 0))

    # 成功请求的 QPS（真正的有效吞吐）
    ok = codes.get(200, 0)
    if elapsed > 0:
        print("\n【有效吞吐】成功 %d 笔 → %.1f 成功/秒" % (ok, ok / elapsed))

    # 抓一条成功响应体，确认返回内容
    for code, ms, body in results:
        if code == 200:
            print("\n【成功响应样例】%s" % body[:160])
            break

    print("=" * 62)

    # 供多进程汇总用：单行 JSON
    import json
    summary = {
        "threads": threads,
        "per_thread": per_thread,
        "total": len(results),
        "elapsed": round(elapsed, 3),
        "qps": round(qps, 1),
        "ok": ok,
        "codes": dict(codes),
        "avg": round(statistics.mean(lat), 1) if lat else 0,
        "p50": round(pct(50), 1),
        "p95": round(pct(95), 1),
        "p99": round(pct(99), 1),
        "max": round(lat[-1], 1) if lat else 0,
    }
    print("JSON:" + json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    main()
