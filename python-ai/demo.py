from urllib.parse import parse_qs

import httpx

DEMO_USERS = {
    "demo-a": [
        {"id": 101, "number": "DEMO-A-001", "status": 1, "orderTime": "2026-11-22 10:00:00"},
        {"id": 102, "number": "DEMO-A-002", "status": 5, "orderTime": "2026-11-21 09:00:00"},
    ],
    "demo-b": [{"id": 201, "number": "DEMO-B-001", "status": 2, "orderTime": "2026-11-22 11:00:00"}],
    "demo-refund": [{"id": 401, "number": "DEMO-REFUND-004", "status": 4}],
}

DEMO_CATALOG = [
    {"id": 1, "name": "基础洗护", "price": 68, "category": "wash", "durationMinutes": 40,
     "suitFor": "小型犬", "description": "洗澡、吹干与基础梳理", "status": "ON_SALE"},
    {"id": 2, "name": "大型犬深层洗护", "price": 128, "category": "wash", "durationMinutes": 75,
     "suitFor": "大型犬", "description": "深层清洁与梳理", "status": "ON_SALE"},
    {"id": 3, "name": "猫咪温和洗护", "price": 108, "category": "wash", "durationMinutes": 60,
     "suitFor": "猫", "description": "温和沐浴与吹干", "status": "ON_SALE"},
    {"id": 4, "name": "下架测试项目", "price": 20, "status": "OFF_SHELF"},
    {"id": 5, "name": "犬用磨牙棒", "price": 25, "category": "snack", "status": "ON_SALE"},
]


def demo_gateway():
    # 每次启动使用独立的演示订单，便于测试完整预约环节。
    users = {name: list(orders) for name, orders in DEMO_USERS.items()}
    created: dict[tuple[str, str], dict] = {}
    items = {row["id"]: row for row in DEMO_CATALOG}

    def dispatch(request: httpx.Request) -> httpx.Response:
        path = request.url.path
        token = request.headers.get("authorization", "").removeprefix("Bearer ")
        if request.method == "POST" and path == "/api/user/login":
            form = parse_qs(request.content.decode("ascii"))
            username = form.get("username", [""])[0]
            if username in users and form.get("password") == ["demo"]:
                return httpx.Response(200, json={"token": username})
            return httpx.Response(401)
        if request.method == "GET" and path == "/api/catalog/list":
            return httpx.Response(200, json={"total": len(items), "records": list(items.values())})
        if request.method == "GET" and path.startswith("/api/catalog/"):
            item = items.get(int(path.rsplit("/", 1)[-1]))
            return httpx.Response(200, json=item) if item else httpx.Response(404)
        eligibility_path = path.startswith("/api/order/") and path.endswith("/refund-eligibility")
        if (path in ("/api/order/list", "/api/order/create") or eligibility_path) and token not in users:
            return httpx.Response(401)
        if request.method == "GET" and eligibility_path:
            order_id = int(path.split("/")[-2])
            order = next((row for row in users[token] if row["id"] == order_id), None)
            if order is None:
                return httpx.Response(404)
            status = order["status"]
            eligible = status in (2, 3)
            if eligible:
                message = "当前状态可申请退款；提交申请时会再次校验订单状态。"
            elif status == 1:
                message = "待付款订单可直接取消，不需要申请退款。"
            elif status in (4, 5):
                message = "当前状态不支持在此流程退款，可联系门店处理。"
            elif status == 6:
                message = "订单已取消，不可申请退款。"
            else:
                message = "订单已退款，请勿重复申请。"
            return httpx.Response(200, json={
                "orderId": order_id, "number": order["number"], "status": status,
                "statusText": {1: "待付款", 2: "待服务", 3: "服务中", 4: "待确认",
                               5: "服务已完成", 6: "已取消", 7: "已退款"}[status],
                "eligible": eligible, "message": message,
            })
        if request.method == "GET" and path == "/api/order/list":
            status = request.url.params.get("status")
            rows = [row for row in users[token] if status is None or str(row["status"]) == status]
            return httpx.Response(200, json={"total": len(rows), "records": rows[:5]})
        if request.method == "POST" and path == "/api/order/create":
            form = dict(parse_qs(request.content.decode("ascii")))
            request_id = form["requestId"][0]
            key = token, request_id
            if key in created:
                return httpx.Response(409)
            item = items[int(form["dishId"][0])]
            receipt = {"orderNo": "DEMO-PW" + request_id, "orderId": len(created) + 1,
                       "amount": item["price"]}
            created[key] = receipt
            users[token].insert(0, {
                "id": 1000 + len(created),
                "number": receipt["orderNo"], "status": 1, "appointmentTime": form["appointmentTime"][0],
            })
            return httpx.Response(200, json=receipt)
        return httpx.Response(404)

    return dispatch
