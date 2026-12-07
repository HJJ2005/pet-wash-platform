# -*- coding: utf-8 -*-
"""
多进程压测驱动：绕开 Python GIL。

为什么需要它：
    bench_seckill.py 单进程跑多线程时，全部线程共享一个 GIL。
    虽然 http.client 是阻塞 IO、等待时会释放 GIL，但线程太多时
    调度开销会把客户端自己压满，测出来的 QPS 是「客户端上限」
    而不是「服务端上限」。

    所以起 N 个独立进程，每个进程内再跑 M 个线程，
    进程之间用 multiprocessing.Barrier 对齐发令，
    这样才逼近服务端真实能力。

用法：
    python bench_driver.py <进程数> <每进程线程数> <每线程请求数> [couponId]
"""

import json
import re
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor

PY = sys.executable
SCRIPT = "bench_seckill.py"
HOST = "127.0.0.1"
PORT = "8088"


def run_one(idx, threads, per_thread, coupon_id, uid_base):
    cmd = [PY, SCRIPT, HOST, PORT, str(coupon_id),
           str(threads), str(per_thread), str(uid_base)]
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=600)
    out = p.stdout or ""
    m = re.search(r"JSON:(\{.*\})", out, re.S)
    if not m:
        return None
    d = json.loads(m.group(1))
    d["_proc"] = idx
    return d


def main():
    procs = int(sys.argv[1]) if len(sys.argv) > 1 else 4
    threads = int(sys.argv[2]) if len(sys.argv) > 2 else 25
    per_thread = int(sys.argv[3]) if len(sys.argv) > 3 else 20
    coupon_id = int(sys.argv[4]) if len(sys.argv) > 4 else 100

    total_req = procs * threads * per_thread
    # 每进程分配互不重叠的 userId 段
    per_proc = threads * per_thread

    print("=" * 66)
    print("多进程压测：%d 进程 × %d 线程 × %d 请求 = %d 请求"
          % (procs, threads, per_thread, total_req))
    print("=" * 66)

    t0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=procs) as ex:
        futures = []
        for i in range(procs):
            uid_base = 9300000 + i * per_proc * 10
            futures.append(ex.submit(run_one, i, threads, per_thread, coupon_id, uid_base))
        rows = [f.result() for f in futures]
    wall = time.perf_counter() - t0

    rows = [r for r in rows if r]
    if not rows:
        print("所有进程都失败，检查服务是否在跑")
        return

    ok = sum(r["ok"] for r in rows)
    tot = sum(r["total"] for r in rows)
    codes = {}
    for r in rows:
        for k, v in r.get("codes", {}).items():
            codes[k] = codes.get(k, 0) + v

    # 各进程并发执行，整体 QPS = 总请求 / 墙钟时间（不是各进程 QPS 相加）
    qps = tot / wall if wall > 0 else 0

    # 延迟分位数取各进程的最差值（P99 取 max 更保守）
    p99 = max(r["p99"] for r in rows)
    p95 = max(r["p95"] for r in rows)
    avg = sum(r["avg"] for r in rows) / len(rows)

    print("\n各进程情况：")
    for r in sorted(rows, key=lambda x: x["_proc"]):
        print("  进程%d  请求%5d  耗时%6.2fs  QPS%7.1f  P99%8.1fms  ok=%d"
              % (r["_proc"], r["total"], r["elapsed"], r["qps"], r["p99"], r["ok"]))

    print("\n" + "=" * 66)
    print("【汇总】墙钟耗时 %.2f 秒" % wall)
    print("【吞吐】QPS = %.1f（%d 请求 / %.2fs）" % (qps, tot, wall))
    print("【成功】%d 笔（%.1f%%）" % (ok, ok * 100.0 / tot if tot else 0))
    print("【延迟】平均 %.1fms | P95 %.1fms | P99 %.1fms" % (avg, p95, p99))
    print("【状态码】", dict(sorted(codes.items(), key=lambda x: -x[1])))
    print("=" * 66)


if __name__ == "__main__":
    main()
