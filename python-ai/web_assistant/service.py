import re
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from fastapi import HTTPException

from assistant_rules import FAQ, order_status
from model_intent import BookingIntent, CatalogIntent, FaqIntent, Intent, OrderIntent, UnknownIntent

from .conversations import Conversation

LOCAL_TIMEZONE = ZoneInfo("Asia/Shanghai")
POSITION = re.compile(r"第\s*([1-5一二三四五])\s*(?:个|项|款|号)?")
CLOCK = re.compile(r"(?<!\d)([01]?\d|2[0-3])(?:[:：]([0-5]\d)|点(半|[0-5]?\d分?)?)(?!\d)")
DAY_HINT = re.compile(r"今天|明天|后天|周[一二三四五六日天]|星期|上午|下午|晚上|\d{4}-\d{2}-\d{2}")


def require_order_token(token: str | None) -> str:
    """查单前检查是否带了 Token，账号身份由 Java 网关验证。"""
    if not token:
        raise HTTPException(401, "请先登录，再查询本人订单。", headers={"WWW-Authenticate": "Bearer"})
    return token


def is_personal_refund_query(message: str) -> bool:
    has_refund_question = any(word in message for word in ("退款", "退钱", "退费")) and any(
        word in message for word in ("能", "可以", "是否", "可不可以", "资格", "条件")
    )
    has_order_reference = any(word in message for word in ("订单", "预约")) and any(
        word in message for word in ("我的", "我这笔", "我那笔", "我约的", "我预约的", "本人")
    )
    return has_refund_question and has_order_reference


def local_time(message: str, now: datetime) -> str | None:
    clock = CLOCK.search(message)
    if not clock:
        return None
    explicit = re.search(r"\b(\d{4}-\d{2}-\d{2})(?=[T\s])", message)
    try:
        if explicit:
            day = datetime.fromisoformat(explicit[1]).date()
        else:
            offset = next((n for text, n in (("后天", 2), ("明天", 1), ("今天", 0)) if text in message), None)
            if offset is None:
                return None
            day = now.date() + timedelta(days=offset)
        hour = int(clock[1])
        if any(word in message for word in ("下午", "晚上")) and hour < 12:
            hour += 12
        minute_text = clock[2] or clock[3] or "0"
        minute = 30 if minute_text == "半" else int(minute_text.removesuffix("分"))
        return datetime(day.year, day.month, day.day, hour, minute).isoformat(timespec="minutes")
    except ValueError:
        return None


def fallback(message: str, session: Conversation, now: datetime) -> Intent:
    position_match = POSITION.search(message)
    position = "12345一二三四五".index(position_match[1]) % 5 + 1 if position_match else None
    if position is None and session.selection and any(word in message for word in ("这个", "这款", "它")):
        position = next((i for i, item in enumerate(session.services, 1) if item.id == session.selection.id), None)
    service_type = 1 if "上门" in message else 2 if "到店" in message else None
    time = local_time(message, now)
    how_to = any(word in message for word in ("怎么", "如何", "规则", "能不能", "可以取消", "退款条件"))
    if is_personal_refund_query(message):
        return OrderIntent(status=order_status(message), check_refund_eligibility=True)
    if any(word in message for word in ("退款", "退钱", "退费")) and (
        how_to or any(word in message for word in ("能退", "可以退", "条件", "是否", "支持"))
    ):
        return FaqIntent(topic="refund")
    is_booking = not how_to and any(word in message for word in (
        "帮我约", "帮我预约", "我要预约", "我想预约", "我想约", "预订", "就约",
    ))
    if is_booking or (session.preparing and not how_to and (position or service_type or CLOCK.search(message))):
        keyword = next((word for word in ("药浴", "洗澡", "美容", "基础洗护") if word in message), None)
        return BookingIntent(position=position, keyword=keyword, service_type=service_type, appointment_time=time)
    if not any(word in message for word in ("他人", "别人的", "帮朋友")):
        personal_order = (
            any(word in message for word in ("订单", "预约"))
            and any(word in message for word in ("我的", "我有", "帮我查", "我约的"))
        )
        if order_status(message) is not None or personal_order or ("订单" in message and not how_to):
            if not any(word in message for word in ("怎么取消", "取消订单", "怎么退款", "申请退款", "支付订单")):
                return OrderIntent(status=order_status(message))
    if position:
        return CatalogIntent(position=position)
    budget = re.search(r"(\d{1,6}(?:\.\d{1,2})?)\s*(?:元|块)(?:钱)?\s*(?:以?内|以下|预算)?", message)
    audience = next((word for word in ("大型犬", "小型犬", "猫") if word in message), None)
    keyword = next((word for word in ("药浴", "洗澡", "美容", "基础洗护") if word in message), None)
    if budget or audience or (keyword and "预约" not in message) or any(word in message for word in ("套餐", "推荐", "服务项目")):
        limit = float(budget[1]) if budget else None
        return CatalogIntent(keyword=keyword, audience=audience, max_price=limit if limit is None or limit <= 100000 else None)
    for topic, (keywords, _) in FAQ.items():
        if any(word in message for word in keywords):
            return FaqIntent(topic=topic)
    if any(word in message for word in ("退费", "退款", "售后")):
        return FaqIntent(topic="refund")
    return UnknownIntent()


def mixed_catalog_faq(message: str) -> bool:
    """识别同一句里明确提出的目录查询和退款/取消规则问题。"""
    has_service_query = (
        any(word in message for word in ("洗护", "洗澡", "美容", "套餐", "服务"))
        and any(word in message for word in ("多少钱", "价格", "费用", "收费", "退款", "取消"))
    )
    has_policy_query = any(word in message for word in ("退款", "退钱", "退费", "取消")) and any(
        word in message for word in ("条件", "规则", "能不能", "可以", "怎么", "是否", "不去了")
    )
    return has_service_query and has_policy_query


def mixed_policy_topic(message: str) -> str:
    """组合问题按用户明确询问的规则主题检索，避免价格意图覆盖退款意图。"""
    if any(word in message for word in ("退款", "退钱", "退费")):
        return "refund"
    return "cancel"
