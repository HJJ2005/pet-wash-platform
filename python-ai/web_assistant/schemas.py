from typing import Annotated, Literal
from uuid import UUID

from pydantic import BaseModel, Field, StringConstraints

from gateway import CatalogItem, OrderPage, RefundEligibility


class ChatRequest(BaseModel):
    """网页发送给聊天接口的请求体。"""

    # 去掉首尾空白再检查长度，全空格的消息也会被拒绝。
    message: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=300)]
    conversation_id: UUID | None = None


class PolicySource(BaseModel):
    id: str
    title: str
    text: str


class BookingPreview(BaseModel):
    id: UUID
    item: CatalogItem
    service_type: Literal[1, 2]
    appointment_time: str


class ConfirmBooking(BaseModel, extra="forbid"):
    conversation_id: UUID
    booking_id: UUID
    contact_name: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=50)] | None = None
    contact_phone: Annotated[str, Field(pattern=r"^1[3-9][0-9]{9}$")] | None = None
    address: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=200)] | None = None


class ChatResponse(BaseModel):
    """网页收到的回复，intent 用于区分订单、常见问题和其他消息。"""

    intent: Literal["orders", "faq", "catalog", "mixed", "booking", "unknown"]
    answer: str
    # 只有订单查询才返回结构化数据，未查到订单时 records 是空列表。
    orders: OrderPage | None = None
    refund_eligibility: list[RefundEligibility] = Field(default_factory=list)
    services: list[CatalogItem] = Field(default_factory=list)
    sources: list[PolicySource] = Field(default_factory=list)
    booking: BookingPreview | None = None
