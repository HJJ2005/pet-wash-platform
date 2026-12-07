"""Exercise real Java + FastAPI boundaries; refuses unmarked databases."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
import json
from pathlib import Path
import secrets
import shutil
import subprocess
import time
from uuid import uuid4

import httpx

import stack


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path, default=stack.RUNTIME)
    parser.add_argument("--skip-java-concurrency", action="store_true")
    args = parser.parse_args()
    stack.RUNTIME = args.runtime.resolve()
    if not stack.RUNTIME.is_relative_to(stack.ROOT / ".isolated"):
        raise RuntimeError("Runtime must be within .isolated.")
    stack.STATE = stack.RUNTIME / "state.json"
    state = stack.load_verified()
    suffix = uuid4().hex[:6]
    evidence = {"environment": state["identity"], "checks": [], "timestamp": datetime.now().isoformat()}

    def passed(name, **details):
        evidence["checks"].append({"name": name, "result": "passed", **details})
        (stack.RUNTIME / "verification.json").write_text(
            json.dumps(evidence, indent=2, ensure_ascii=False), encoding="utf-8",
        )
        print(f"PASS {name}", flush=True)

    def query(statement):
        return stack.sql(state, statement)

    with httpx.Client(base_url="http://127.0.0.1:18080/api/", timeout=25, trust_env=False) as java, \
            httpx.Client(base_url="http://127.0.0.1:18014", timeout=25, trust_env=False) as ai:

        def call(method, route, token=None, expected=200, **kwargs):
            headers = kwargs.pop("headers", {})
            if token:
                headers["Authorization"] = f"Bearer {token}"
            response = java.request(method, route, headers=headers, **kwargs)
            assert response.status_code == expected, (route, response.status_code, response.text[:500])
            return response.json() if response.content else None

        def register(label):
            return call("POST", "user/register", json={
                "username": f"it_{label}_{suffix}", "name": "Integration test",
                "password": secrets.token_hex(16),
            })

        admin = register("admin")
        user = register("customer")
        other = register("other")
        query(f"UPDATE pet_user.user SET role='ADMIN' WHERE id={int(admin['userId'])}")
        # Registration's old JWT remains CUSTOMER; role changes require a new login.
        # The dedicated operator token is minted through a fresh account login below.
        admin_password = secrets.token_hex(16)
        admin_name = f"it_operator_{suffix}"
        call("POST", "user/register", json={"username": admin_name, "password": admin_password, "name": "Integration operator"})
        query(f"UPDATE pet_user.user SET role='ADMIN' WHERE username='{admin_name}'")
        operator = call("POST", "user/login", data={"username": admin_name, "password": admin_password})
        token = user["token"]
        headers = {"Authorization": f"Bearer {token}"}
        call("GET", "order/list", expected=401, headers={"X-User-Id": str(user["userId"])})
        call("GET", "order/admin/list", token, expected=403)
        call("GET", "order/admin/list", admin["token"], expected=403)
        call("GET", "order/admin/list", operator["token"])
        passed("gateway authentication, forged identity and stale role tokens")

        dish = call("POST", "catalog", operator["token"], json={
            "name": f"基础洗护 {suffix}", "category": "wash", "price": 68,
            "durationMinutes": 40, "suitFor": "小型犬",
            "includes": "洗澡|吹干|修甲", "status": "ON_SALE",
        })
        dish_id = int(dish["id"])
        query(f"INSERT INTO pet_inventory.stock_bucket(dish_id,bucket_no,quantity) VALUES({dish_id},0,50)")
        start = (datetime.now() + timedelta(days=80)).replace(hour=15, minute=0, second=0, microsecond=0)

        def create(index, *, owner=token, **extra):
            form = {
                "dishId": dish_id, "count": 1, "requestId": f"it-{suffix}-{index}",
                "serviceType": 2, "appointmentTime": (start + timedelta(hours=index)).strftime("%Y-%m-%dT%H:%M"),
            }
            form.update(extra)
            return call("POST", "order/create", owner, params=form)

        order = create(0)
        order_id = int(order["orderId"])
        call("GET", f"order/{order_id}", other["token"], expected=403)
        call("POST", f"order/{order_id}/pay", other["token"], expected=403)
        own = call("GET", "order/list", token, params={"userId": other["userId"]},
                   headers={"X-User-Id": str(other["userId"])})
        assert all(int(item["userId"]) == user["userId"] for item in own["records"])
        passed("order ownership and gateway stripping of forged user header")

        before = int(query(f"SELECT SUM(quantity) FROM pet_inventory.stock_bucket WHERE dish_id={dish_id}"))
        failure_id = f"rollback-{suffix}"
        call("POST", "order/create", token, expected=500, params={
            "dishId": dish_id, "count": 1, "requestId": failure_id,
            "serviceType": 2, "appointmentTime": start.strftime("%Y-%m-%dT%H:%M"), "fail": "true",
        })
        assert query(f"SELECT COUNT(*) FROM pet_order.orders WHERE number='PW{failure_id}'") == "0"
        assert int(query(f"SELECT SUM(quantity) FROM pet_inventory.stock_bucket WHERE dish_id={dish_id}")) == before
        assert query(f"SELECT COUNT(*) FROM pet_order.mq_send_log WHERE biz_key='PW{failure_id}'") == "0"
        passed("Seata create failure rolls back order, stock and local outbox")

        policy = ai.post("/chat", json={"message": "退款条件是什么？"})
        assert policy.status_code == 200 and policy.json()["sources"][0]["id"] == "PW-03"
        assert ai.post("/chat", json={"message": "我的待确认订单能退款吗？"}).status_code == 401
        call("POST", f"order/{order_id}/pay", token)
        call("POST", f"order/{order_id}/pay", token)
        call("POST", f"order/admin/{order_id}/advance", operator["token"], params={"action": "start"})
        call("POST", f"order/admin/{order_id}/advance", operator["token"], params={"action": "deliver"})
        eligibility = ai.post("/chat", headers=headers, json={"message": "我的待确认订单能退款吗？"})
        assert eligibility.status_code == 200
        assert eligibility.json()["refund_eligibility"][0]["eligible"] is False
        assert eligibility.json()["orders"]["records"][0]["id"] == order_id
        passed("FastAPI to Java live order and refund eligibility, anonymous rule access")

        scope = str(uuid4())
        count_before = query(f"SELECT COUNT(*) FROM pet_order.orders WHERE user_id={user['userId']}")
        catalog = ai.post("/chat", headers=headers, json={
            "message": "150元以内有哪些洗护套餐？", "conversation_id": scope,
        })
        assert catalog.status_code == 200 and catalog.json()["services"]
        draft = ai.post("/chat", headers=headers, json={
            "message": "帮我预约第一个，到店，明天 15:00", "conversation_id": scope,
        })
        assert draft.status_code == 200, draft.text
        preview = draft.json()["booking"]
        assert preview is not None, draft.text
        assert query(f"SELECT COUNT(*) FROM pet_order.orders WHERE user_id={user['userId']}") == count_before
        confirm = {"conversation_id": scope, "booking_id": preview["id"]}
        assert ai.post("/chat/booking/confirm", json=confirm).status_code == 401
        assert ai.post("/chat/booking/confirm", json=confirm,
                       headers={"Authorization": f"Bearer {other['token']}"}).status_code == 409
        receipt = ai.post("/chat/booking/confirm", headers=headers, json=confirm)
        assert receipt.status_code == 200, receipt.text
        repeated = ai.post("/chat/booking/confirm", headers=headers, json=confirm)
        assert repeated.json() == receipt.json()
        assert int(query(f"SELECT COUNT(*) FROM pet_order.orders WHERE user_id={user['userId']}")) == int(count_before) + 1
        call("POST", f"order/{receipt.json()['orderId']}/cancel", token)
        passed("LangGraph live catalog, confirmation, account isolation and repeated confirmation")

        # A real conditional stock UPDATE under concurrent HTTP requests must never oversell.
        query(f"INSERT INTO pet_inventory.stock_bucket(dish_id,bucket_no,quantity) VALUES({dish_id + 100000},0,3)")
        with httpx.Client(base_url="http://127.0.0.1:18085", timeout=25, trust_env=False) as inventory:
            def deduct(_):
                result = inventory.post("/inventory/deduct", params={"dishId": dish_id + 100000, "count": 1})
                assert result.status_code == 200, result.text
                return result.json().get("success") is True
            with ThreadPoolExecutor(max_workers=10) as pool:
                wins = sum(pool.map(deduct, range(10)))
        assert wins == 3
        assert query(f"SELECT SUM(quantity) FROM pet_inventory.stock_bucket WHERE dish_id={dish_id + 100000}") == "0"
        passed("real inventory HTTP concurrency: three available units, exactly three winners", attempts=10, winners=3)

        # Run the real XXL executor handler twice to verify compensation and idempotence.
        expiring = create(2)
        query(f"UPDATE pet_order.orders SET order_time=NOW()-INTERVAL 31 MINUTE WHERE id={int(expiring['orderId'])}")
        with httpx.Client(timeout=10, trust_env=False) as executor:
            for execution in range(2):
                job = executor.post("http://127.0.0.1:19999/run", headers={"XXL-JOB-ACCESS-TOKEN": "default_token"}, json={
                    "jobId": 88001, "executorHandler": "closeTimeoutOrderJob", "executorParams": "",
                    "executorBlockStrategy": "SERIAL_EXECUTION", "executorTimeout": 0,
                    "logId": 99001 + execution, "logDateTime": int(time.time() * 1000),
                    "glueType": "BEAN", "glueSource": "", "glueUpdatetime": 0, "broadcastIndex": 0, "broadcastTotal": 1,
                })
                assert job.status_code == 200 and job.json()["code"] == 200, job.text
                stack.wait_for(lambda: query(f"SELECT status FROM pet_order.orders WHERE id={int(expiring['orderId'])}") == "6",
                               "XXL compensation", timeout=30)
                time.sleep(1)
        passed("XXL executor real job compensation and repeated execution")

        # Order events must reach both notification consumer groups exactly once.
        stack.wait_for(lambda: int(query(
            f"SELECT COUNT(*) FROM pet_order.mq_consume_log WHERE biz_key='{order['orderNo']}'"
        )) >= 2, "RocketMQ notification consumption", timeout=40)
        assert query(f"SELECT COUNT(*) FROM pet_order.mq_consume_log WHERE biz_key='{order['orderNo']}'") == "2"
        passed("RocketMQ real broker and both notification consumers")

        query(f"UPDATE pet_order.mq_send_log SET status=2, retry_count=0, "
              f"update_time=NOW()-INTERVAL 2 MINUTE WHERE biz_key='{order['orderNo']}'")
        stack.wait_for(lambda: query(
            f"SELECT status FROM pet_order.mq_send_log WHERE biz_key='{order['orderNo']}'"
        ) == "1", "scheduled outbox resend", timeout=45)
        time.sleep(2)
        assert query(f"SELECT COUNT(*) FROM pet_order.mq_consume_log WHERE biz_key='{order['orderNo']}'") == "2"
        passed("scheduled outbox resend and duplicate notification consumption")

        coupon = call("POST", "seckill/coupon", operator["token"], json={
            "title": f"Integration {suffix}", "discountAmount": 10, "threshold": 0, "price": 0,
            "totalStock": 3, "startTime": (datetime.now() - timedelta(days=1)).strftime("%Y-%m-%dT%H:%M"),
            "endTime": (datetime.now() + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M"), "status": 1,
        })
        coupon_id = int(coupon["id"])
        call("POST", f"seckill/preheat/{coupon_id}", operator["token"])
        seekers = [register(f"sk{i}") for i in range(10)]

        def claim(account):
            response = java.post(f"seckill/{coupon_id}", headers={"Authorization": f"Bearer {account['token']}"})
            assert response.status_code in (200, 409), response.text
            return account, response.status_code

        with ThreadPoolExecutor(max_workers=10) as pool:
            claimed = list(pool.map(claim, seekers))
        winners = [account for account, status in claimed if status == 200]
        assert len(winners) == 3, claimed
        assert call("POST", f"seckill/preheat/{coupon_id}", operator["token"])["redisStock"] == 0
        stack.wait_for(lambda: query(
            f"SELECT COUNT(*) FROM pet_seckill.user_coupon WHERE coupon_id={coupon_id}"
        ) == "3", "async coupon grants", timeout=40)
        assert str(call("GET", f"seckill/stock/{coupon_id}")["redisStock"]) == "0"
        call("POST", f"seckill/{coupon_id}", winners[0]["token"], expected=409)
        assert query(f"SELECT COUNT(*) FROM pet_seckill.user_coupon WHERE coupon_id={coupon_id}") == "3"
        passed("Redis Lua coupon concurrency, safe repeated preheat, async grant and duplicate rejection", attempts=10, winners=3)

        if not args.skip_java_concurrency:
            accounts = [register(f"con{i}") for i in range(20)]
            maven = shutil.which("mvn")
            if maven is None:
                raise RuntimeError("Maven not available.")
            result = subprocess.run([
                maven, "-pl", "pet-order", "-DskipTests=false", "-Dtest=IdempotentApiTest",
                "-DrunLiveOrderIntegration=true", "-Dorder.test.environment=isolated",
                "-Dorder.test.baseUrl=http://127.0.0.1:18084",
                f"-Dorder.test.dishId={dish_id}",
                "-Dorder.test.userIds=" + ",".join(str(item["userId"]) for item in accounts), "test",
            ], cwd=stack.ROOT, capture_output=True, timeout=180)
            (stack.RUNTIME / "java-concurrency.log").write_bytes(result.stdout + result.stderr)
            assert result.returncode == 0, f"See {stack.RUNTIME / 'java-concurrency.log'}"
            passed("Java serial duplicate, same-user 20-way and cross-user 20-way duplicate requestId")

        call("PUT", f"catalog/{dish_id}", operator["token"], json={"status": "OFF_SHELF"})
        # Dedicated local demo accounts; these exist only in this isolated database.
        for username, password, role in [
            ("resume_user", "PetWash2026!", "CUSTOMER"),
            ("resume_admin", "PetWashAdmin2026!", "ADMIN"),
        ]:
            response = java.post("user/register", json={"username": username, "password": password, "name": username})
            assert response.status_code in (200, 409)
            if response.status_code == 200 and role == "ADMIN":
                query(f"UPDATE pet_user.user SET role='ADMIN' WHERE username='{username}'")
        passed("isolated browser demonstration accounts ready")
        print(f"Evidence: {stack.RUNTIME / 'verification.json'}", flush=True)


if __name__ == "__main__":
    main()
