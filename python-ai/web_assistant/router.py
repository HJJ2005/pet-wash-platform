from datetime import datetime
from typing import Annotated
from uuid import uuid4

from fastapi import APIRouter, Depends, HTTPException, Request, Response
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from gateway import BookingReceipt

from .booking import submit_booking
from .schemas import ChatRequest, ChatResponse, ConfirmBooking
from .service import LOCAL_TIMEZONE, require_order_token
from .workflow import request_token_context

router = APIRouter(tags=["助手"])

# 允许匿名用户咨询常见问题。查单分支会检查是否提供了 Token。
bearer = HTTPBearer(auto_error=False)
Credentials = Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)]


def require_token(credentials: Credentials) -> str:
    """供必须登录的 GET /orders 接口使用。"""
    return require_order_token(credentials.credentials if credentials is not None else None)


@router.post("/chat", response_model=ChatResponse)
async def chat(
    body: ChatRequest, request: Request, response: Response, credentials: Credentials,
) -> ChatResponse:
    """接收网页消息，把业务处理交给 service.py。"""
    state = request.app.state
    token = credentials.credentials if credentials is not None else None
    conversation_id = body.conversation_id or uuid4()
    session = state.conversations.get(token, conversation_id)
    if session is None:
        raise HTTPException(503, "助手当前繁忙，请稍后再试。")
    response.headers["Cache-Control"] = "no-store"
    response.headers["X-Conversation-Id"] = str(conversation_id)
    # 同一会话逐条处理，避免两个并发请求交错修改预约草稿。
    async with session.lock:
        with request_token_context(token):
            result = await state.assistant_graph.ainvoke({
                "message": body.message,
                "session": session,
                "now": datetime.now(LOCAL_TIMEZONE),
            })
            return result["response"]


@router.post("/chat/booking/confirm", response_model=BookingReceipt)
async def confirm_booking(
    body: ConfirmBooking, request: Request, response: Response,
    token: Annotated[str, Depends(require_token)],
) -> BookingReceipt:
    state = request.app.state
    session = state.conversations.get(token, body.conversation_id, create=False)
    if session is None:
        raise HTTPException(409, "没有找到当前登录会话的摘要，请登录后重新准备预约。")
    response.headers["Cache-Control"] = "no-store"
    async with session.lock:
        return await submit_booking(body, session, token, state.gateway, datetime.now(LOCAL_TIMEZONE))
