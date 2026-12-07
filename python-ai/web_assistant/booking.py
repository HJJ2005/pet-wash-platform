from datetime import datetime
from uuid import uuid4

from fastapi import HTTPException
from langchain_core.tools import StructuredTool

from gateway import BookingReceipt, JavaGateway
from model_intent import BookingIntent

from .catalog import bookable
from .conversations import Conversation
from .schemas import BookingPreview, ChatResponse, ConfirmBooking


def future_time(value: str, now: datetime) -> bool:
    try:
        return datetime.fromisoformat(value) > now.replace(tzinfo=None)
    except ValueError:
        return False


async def prepare_booking(
    intent: BookingIntent, session: Conversation, tools: StructuredTool, now: datetime,
) -> ChatResponse:
    if session.receipt is not None:
        session.reset_booking()
    session.preparing = True
    if intent.position is not None:
        if intent.position > len(session.services):
            return ChatResponse(intent="booking", answer="没找到这个序号，请先问我有哪些洗护套餐。")
        session.selection = session.services[intent.position - 1]
    elif intent.keyword:
        options = await tools.ainvoke({"keyword": intent.keyword})
        exact = next((item for item in options if item.name == intent.keyword), None)
        if exact is None and len(options) != 1:
            session.preview = None
            session.selection = None
            session.services = options
        else:
            session.selection = exact or options[0]
    if intent.service_type is not None:
        session.service_type = intent.service_type
    if intent.appointment_time is not None:
        session.appointment_time = intent.appointment_time if future_time(intent.appointment_time, now) else None

    missing = [
        label for value, label in (
            (session.selection, "选一个洗护项目，例如「约第一个」"),
            (session.service_type, "选择到店或上门"),
            (session.appointment_time, "给出未来的具体时间，例如「明天 15:00」"),
        ) if value is None
    ]
    if missing:
        session.preview = None
        return ChatResponse(intent="booking", answer="还需要你" + "、".join(missing) + "。",
                            services=session.services if session.selection is None else [])

    # 摘要只保存服务端确认过的公共字段。生成摘要本身不执行写操作。
    if (
        session.preview is None or session.preview.item != session.selection
        or session.preview.service_type != session.service_type
        or session.preview.appointment_time != session.appointment_time
    ):
        session.preview = BookingPreview(
            id=uuid4(), item=session.selection, service_type=session.service_type,
            appointment_time=session.appointment_time,
        )
    return ChatResponse(intent="booking", answer="请核对预约信息。确认时由系统校验实际可用名额。", booking=session.preview)


async def submit_booking(
    body: ConfirmBooking, session: Conversation, token: str, gateway: JavaGateway, now: datetime,
) -> BookingReceipt:
    preview = session.preview
    if preview is None or preview.id != body.booking_id:
        raise HTTPException(409, "这份预约摘要已失效，请重新核对最新摘要。")
    if session.receipt is not None:
        return session.receipt
    if not future_time(preview.appointment_time, now):
        session.preview = None
        session.appointment_time = None
        raise HTTPException(409, "预约时间已过，请选择新的服务时间。")
    form = {
        "dishId": preview.item.id, "count": 1, "requestId": preview.id.hex,
        "serviceType": preview.service_type, "appointmentTime": preview.appointment_time,
    }
    if preview.service_type == 1:
        if not all((body.contact_name, body.contact_phone, body.address)):
            raise HTTPException(422, "上门预约请填写联系人、联系电话和服务地址。")
        form.update(contactName=body.contact_name, contactPhone=body.contact_phone, address=body.address)
    latest = await gateway.catalog_item(preview.item.id)
    if latest is None or not bookable(latest) or (latest.price, latest.name) != (preview.item.price, preview.item.name):
        session.reset_booking()
        raise HTTPException(409, "项目已下架或价格有变，请重新查询套餐并确认。")
    # 同一摘要重试沿用 requestId。Java 在写订单时负责幂等、时段容量和库存校验。
    session.receipt = await gateway.create_booking(token, form)
    session.preparing = False
    return session.receipt
