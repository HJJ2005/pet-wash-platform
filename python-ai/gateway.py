from decimal import Decimal
from typing import Annotated

import httpx
from fastapi import HTTPException
from pydantic import BaseModel, Field, ValidationError

OrderStatus = Annotated[int, Field(ge=1, le=7)]


class Order(BaseModel):
    number: str
    status: OrderStatus
    id: int | None = None
    orderTime: str | None = None
    appointmentTime: str | None = None


class OrderPage(BaseModel):
    total: int = Field(ge=0)
    records: list[Order]


class RefundEligibility(BaseModel):
    orderId: int
    number: str
    status: OrderStatus
    statusText: str
    eligible: bool
    message: str


class LoginResult(BaseModel):
    token: str = Field(min_length=1)


class CatalogItem(BaseModel):
    id: int = Field(gt=0)
    name: str
    price: Decimal = Field(ge=0)
    category: str | None = None
    durationMinutes: int | None = None
    suitFor: str | None = None
    subtitle: str | None = None
    includes: str | None = None
    description: str | None = None
    status: str


class CatalogPage(BaseModel):
    total: int = Field(ge=0)
    records: list[CatalogItem]


class BookingReceipt(BaseModel):
    orderNo: str
    orderId: int
    amount: Decimal = Field(ge=0)


class JavaGateway:
    def __init__(self, client: httpx.AsyncClient):
        self.client = client

    async def request(self, method: str, path: str, *, allowed_missing: bool = False, **kwargs) -> httpx.Response:
        try:
            response = await self.client.request(method, path, **kwargs)
        except httpx.TimeoutException:
            if path == "/api/order/create":
                raise HTTPException(504, "暂时无法确认预约结果，请先在「我的订单」中核对，不要重复提交。") from None
            raise HTTPException(504, "Java 网关请求超时，请稍后重试。") from None
        except httpx.RequestError:
            raise HTTPException(502, "Java 网关暂时不可达。") from None

        if response.status_code == 401:
            message = "用户名或密码错误。" if path == "/api/user/login" else "登录已失效，请重新登录。"
            raise HTTPException(401, message, headers={"WWW-Authenticate": "Bearer"})
        if response.status_code == 403:
            raise HTTPException(403, "当前账号没有访问权限。")
        if allowed_missing and response.status_code == 404:
            return response
        if path == "/api/order/create" and response.status_code in (400, 404, 409, 429):
            messages = {
                400: "预约信息未通过校验，请检查服务时间和联系信息。",
                404: "这个服务项目暂不可预约。",
                409: "该时段、库存或订单状态已变化，请先检查我的订单，再调整预约。",
                429: "请求过于频繁，请稍后再试。",
            }
            raise HTTPException(response.status_code, messages[response.status_code])
        if not response.is_success:
            raise HTTPException(502, "Java 网关未返回成功结果。")
        return response

    async def login(self, username: str, password: str) -> LoginResult:
        response = await self.request(
            "POST", "/api/user/login", data={"username": username, "password": password}
        )
        try:
            return LoginResult.model_validate_json(response.content)
        except ValidationError:
            raise HTTPException(502, "Java 网关返回的登录结果格式异常。") from None

    async def list_orders(self, token: str, status: int | None) -> OrderPage:
        params = {"page": 1, "size": 5}
        if status is not None:
            params["status"] = status
        response = await self.request(
            "GET", "/api/order/list", params=params,
            headers={"Authorization": f"Bearer {token}"},
        )
        try:
            return OrderPage.model_validate_json(response.content)
        except ValidationError:
            raise HTTPException(502, "Java 网关返回的订单数据格式异常。") from None

    async def refund_eligibility(self, token: str, order_id: int) -> RefundEligibility:
        response = await self.request(
            "GET", f"/api/order/{order_id}/refund-eligibility",
            headers={"Authorization": f"Bearer {token}"},
        )
        try:
            return RefundEligibility.model_validate_json(response.content)
        except ValidationError:
            raise HTTPException(502, "Java 网关返回的退款资格格式异常。") from None

    async def catalog(self, page: int) -> CatalogPage:
        response = await self.request("GET", "/api/catalog/list", params={"page": page, "size": 50})
        try:
            return CatalogPage.model_validate_json(response.content)
        except ValidationError:
            raise HTTPException(502, "Java 网关返回的服务目录格式异常。") from None

    async def catalog_item(self, item_id: int) -> CatalogItem | None:
        response = await self.request("GET", f"/api/catalog/{item_id}", allowed_missing=True)
        if response.status_code == 404:
            return None
        try:
            return CatalogItem.model_validate_json(response.content)
        except ValidationError:
            raise HTTPException(502, "Java 网关返回的服务详情格式异常。") from None

    async def create_booking(self, token: str, form: dict) -> BookingReceipt:
        # Java 按现有接口接收预约参数，并从当前登录凭证确定用户。
        response = await self.request(
            "POST", "/api/order/create", data=form,
            headers={"Authorization": f"Bearer {token}"},
            timeout=httpx.Timeout(5.0, read=15.0),
        )
        try:
            return BookingReceipt.model_validate_json(response.content)
        except ValidationError:
            raise HTTPException(502, "暂时无法确认预约结果，请先检查我的订单。") from None
