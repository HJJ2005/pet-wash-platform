"""
并发重复提交测试：N 个线程用同一个 requestId 同时下单。

用途：验证幂等的最后一道防线。
    service 里的 countByNumber 在并发下会有窗口 —— N 个请求可能都查到 0，
    于是都往下走，最后靠 orders 表的 uk_number 唯一索引挡下来。
    预期结果：1 个 200，其余全部 409，库存只扣一次。

用法：
    python dup.py <base_url> <requestId> <并发数>
"""

import http.client
import sys
import threading
from urllib.parse import urlencode, urlparse

base = sys.argv[1]
request_id = sys.argv[2]
n = int(sys.argv[3])

u = urlparse(base)
results = []
lock = threading.Lock()
barrier = threading.Barrier(n)


def worker():
    path = "/order/create?" + urlencode(
        {"userId": 1, "dishId": 1, "count": 1, "requestId": request_id})
    conn = http.client.HTTPConnection(u.hostname, u.port, timeout=30)
    barrier.wait()
    code = -1
    body = ""
    try:
        conn.request("POST", path)
        r = conn.getresponse()
        body = r.read().decode("utf-8", "ignore")
        code = r.status
    except Exception as e:
        body = str(e)
    finally:
        conn.close()
    with lock:
        results.append((code, body))


threads = [threading.Thread(target=worker) for _ in range(n)]
for t in threads:
    t.start()
for t in threads:
    t.join()

codes = {}
for c, _ in results:
    codes[c] = codes.get(c, 0) + 1

print("%s  requestId=%s  并发=%d" % (base, request_id, n))
print("  状态码 " + "   ".join("%s=%d" % (k, v) for k, v in sorted(codes.items())))
for c, body in results:
    if c == 200:
        print("  成功的那个: " + body[:160])
        break
for c, body in results:
    if c != 200:
        print("  被挡的那个: " + body[:160])
        break
