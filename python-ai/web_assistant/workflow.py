import json
from contextlib import contextmanager
from contextvars import ContextVar
from datetime import datetime
from typing import Iterator, TypedDict

from fastapi import HTTPException
from langchain_core.tools import StructuredTool
from langgraph.graph import END, START, StateGraph

from assistant_rules import order_answer
from gateway import JavaGateway
from model_intent import (
    BookingIntent,
    CatalogIntent,
    FaqIntent,
    Intent,
    IntentClassifier,
    OrderIntent,
    UnknownIntent,
)

from .booking import prepare_booking
from .catalog import bookable
from .conversations import Conversation
from .knowledge import PolicyKnowledge
from .schemas import ChatResponse
from .service import (
    CLOCK,
    DAY_HINT,
    LOCAL_TIMEZONE,
    fallback,
    local_time,
    mixed_catalog_faq,
    mixed_policy_topic,
    require_order_token,
)


class AssistantState(TypedDict, total=False):
    message: str
    session: Conversation
    now: datetime
    local_intent: Intent
    intent: Intent
    response: ChatResponse


_request_token: ContextVar[str | None] = ContextVar("assistant_request_token", default=None)


@contextmanager
def request_token_context(token: str | None) -> Iterator[None]:
    """Keep credentials outside graph state so tracing and model context cannot capture them."""
    context_token = _request_token.set(token)
    try:
        yield
    finally:
        _request_token.reset(context_token)


def build_assistant_graph(
    gateway: JavaGateway,
    classifier: IntentClassifier | None,
    tools: StructuredTool,
    knowledge: PolicyKnowledge,
):
    """Build the request workflow; it has no checkpointer and performs no writes."""

    async def classify(state: AssistantState) -> dict:
        message = state["message"]
        session = state["session"]
        now = state.get("now") or datetime.now(LOCAL_TIMEZONE)
        local_intent = fallback(message, session, now)

        # Only public catalog context is sent to the model; credentials and order data stay out.
        context = json.dumps({
            "local_now": now.isoformat(timespec="minutes"),
            "previous_services": [item.name for item in session.services],
            "selected_service": session.selection.name if session.selection else None,
            "booking_in_progress": session.preparing,
            "appointment_time": session.appointment_time if session.preparing else None,
        }, ensure_ascii=False)
        if isinstance(local_intent, OrderIntent) and local_intent.check_refund_eligibility:
            intent = local_intent
        else:
            intent = await classifier.classify(message, context) if classifier is not None else None
            if intent is None or (
                isinstance(intent, UnknownIntent) and isinstance(local_intent, (BookingIntent, CatalogIntent))
            ):
                intent = local_intent
        return {"local_intent": local_intent, "intent": intent or UnknownIntent()}

    def route(state: AssistantState) -> str:
        if mixed_catalog_faq(state["message"]):
            return "mixed"
        intent = state["intent"]
        if isinstance(intent, OrderIntent):
            return "orders"
        if isinstance(intent, FaqIntent):
            return "faq"
        if isinstance(intent, CatalogIntent):
            return "catalog"
        if isinstance(intent, BookingIntent):
            return "booking"
        return "unknown"

    async def mixed(state: AssistantState) -> dict:
        message = state["message"]
        session = state["session"]
        intent = state["intent"]
        local_intent = state["local_intent"]
        catalog_intent = intent if isinstance(intent, CatalogIntent) else (
            local_intent if isinstance(local_intent, CatalogIntent) else CatalogIntent(
                keyword=next((word for word in ("上门洗护", "洗护", "洗澡", "美容") if word in message), None),
            )
        )
        items = await tools.ainvoke(catalog_intent.model_dump(include={"keyword", "audience", "max_price"}))
        sources = await knowledge.retrieve_sources(mixed_policy_topic(message), message)
        policy_answer = "\n".join(source.text for source in sources) or "没有查到相关规则，请联系门店确认。"
        if items:
            service_lines = []
            for item in items:
                details = [f"- {item.name}：¥{item.price:.2f}"]
                if item.durationMinutes:
                    details.append(f"约 {item.durationMinutes} 分钟")
                if item.suitFor:
                    details.append(f"适用：{item.suitFor}")
                if item.includes:
                    details.append(f"服务内容：{item.includes}")
                elif item.subtitle:
                    details.append(item.subtitle)
                service_lines.append("；".join(details))
            catalog_answer = "服务查询结果：\n" + "\n".join(service_lines)
        else:
            catalog_answer = "服务查询结果：未查到符合条件的在售项目。"
        answer = (
            f"{catalog_answer}\n\n退款规则：{policy_answer}\n"
            "具体订单能否退款，还需查询本人订单并由 Java 后端按当前订单状态判断。"
        )
        session.services = items
        return {"response": ChatResponse(intent="mixed", answer=answer, services=items, sources=sources)}

    async def orders(state: AssistantState) -> dict:
        token = require_order_token(_request_token.get())
        intent = state["intent"]
        if not isinstance(intent, OrderIntent):
            intent = OrderIntent()
        orders_page = await gateway.list_orders(token, intent.status)
        if not intent.check_refund_eligibility:
            return {"response": ChatResponse(
                intent="orders", answer=order_answer(orders_page), orders=orders_page,
            )}

        sources = await knowledge.retrieve_sources("refund", state["message"])
        if not orders_page.records:
            return {"response": ChatResponse(
                intent="orders",
                answer="没有查到符合条件的本人订单，暂时无法判断具体订单的退款资格。",
                orders=orders_page, sources=sources,
            )}
        if any(order.id is None for order in orders_page.records):
            raise HTTPException(502, "Java 订单结果缺少订单编号，无法查询退款资格。")
        eligibility = [
            await gateway.refund_eligibility(token, order.id)
            for order in orders_page.records
        ]
        lines = [
            f"订单 {item.number}（{item.statusText}）：{item.message}"
            for item in eligibility
        ]
        return {"response": ChatResponse(
            intent="orders",
            answer="根据 Java 返回的本人订单状态：\n" + "\n".join(lines),
            orders=orders_page, refund_eligibility=eligibility, sources=sources,
        )}

    async def faq(state: AssistantState) -> dict:
        intent = state["intent"]
        if not isinstance(intent, FaqIntent):
            intent = FaqIntent(topic="booking")
        answer, sources = await knowledge.answer(intent.topic, state["message"])
        return {"response": ChatResponse(intent="faq", answer=answer, sources=sources)}

    async def catalog(state: AssistantState) -> dict:
        intent = state["intent"]
        session = state["session"]
        if not isinstance(intent, CatalogIntent):
            intent = CatalogIntent()
        if intent.position is not None:
            if intent.position > len(session.services):
                return {"response": ChatResponse(
                    intent="catalog", answer="当前会话没有这个套餐序号，请先查洗护套餐。",
                )}
            previous = session.services[intent.position - 1]
            fresh = await gateway.catalog_item(previous.id)
            if fresh is None or not bookable(fresh):
                return {"response": ChatResponse(
                    intent="catalog", answer="这个项目已不可预约，请重新查询套餐。",
                )}
            if not session.preparing and session.receipt is None:
                session.selection = fresh
            return {"response": ChatResponse(
                intent="catalog", answer=f"{fresh.name}，标价 ¥{fresh.price:.2f}。", services=[fresh],
            )}
        items = await tools.ainvoke(intent.model_dump(include={"keyword", "audience", "max_price"}))
        session.services = items
        answer = "查到以下在售洗护项目。" if items else "没有查到符合条件的项目，可以调整预算或搜索词。"
        return {"response": ChatResponse(intent="catalog", answer=answer, services=items)}

    async def booking(state: AssistantState) -> dict:
        message = state["message"]
        session = state["session"]
        intent = state["intent"]
        now = state.get("now") or datetime.now(LOCAL_TIMEZONE)
        if not isinstance(intent, BookingIntent):
            intent = BookingIntent()
        if DAY_HINT.search(message) and not CLOCK.search(message):
            session.appointment_time = None
        value = local_time(message, now) or (intent.appointment_time if CLOCK.search(message) else None)
        intent = intent.model_copy(update={"appointment_time": value})
        return {"response": await prepare_booking(intent, session, tools, now)}

    async def unknown(_: AssistantState) -> dict:
        return {"response": ChatResponse(
            intent="unknown", answer="可以问我「我的待付款订单」「洗护套餐」或「退款条件」。",
        )}

    builder = StateGraph(AssistantState)
    builder.add_node("classify", classify)
    builder.add_node("mixed", mixed)
    builder.add_node("orders", orders)
    builder.add_node("faq", faq)
    builder.add_node("catalog", catalog)
    builder.add_node("booking", booking)
    builder.add_node("unknown", unknown)
    builder.add_edge(START, "classify")
    builder.add_conditional_edges("classify", route, {
        "mixed": "mixed",
        "orders": "orders",
        "faq": "faq",
        "catalog": "catalog",
        "booking": "booking",
        "unknown": "unknown",
    })
    for node in ("mixed", "orders", "faq", "catalog", "booking", "unknown"):
        builder.add_edge(node, END)
    return builder.compile()
