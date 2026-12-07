import os
from contextlib import AsyncExitStack, asynccontextmanager
from pathlib import Path
from typing import Annotated

import httpx
from fastapi import Depends, FastAPI, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, SecretStr, StringConstraints

from demo import demo_gateway
from gateway import JavaGateway, LoginResult, OrderPage, OrderStatus
from model_intent import IntentClassifier, make_model
from web_assistant.catalog import catalog_tool
from web_assistant.conversations import ConversationStore
from web_assistant.knowledge import PolicyKnowledge
from web_assistant.router import require_token, router as assistant_router
from web_assistant.workflow import build_assistant_graph

FRONTEND = Path(__file__).resolve().parents[1] / "pet-wash-cloud" / "frontend"


class LoginRequest(BaseModel):
    username: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]
    password: SecretStr = Field(min_length=1, max_length=200)


def create_app(
    *, demo: bool = False, gateway_url: str = "http://127.0.0.1:8080",
    transport: httpx.AsyncBaseTransport | None = None,
    model_key: str = "",
    model_transport: httpx.AsyncBaseTransport | None = None,
) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI):
        gateway_transport = httpx.MockTransport(demo_gateway()) if demo else transport
        async with AsyncExitStack() as clients:
            client = await clients.enter_async_context(httpx.AsyncClient(
                base_url=gateway_url, timeout=5.0, transport=gateway_transport, trust_env=False,
            ))
            app.state.gateway = JavaGateway(client)
            model = None
            if model_key:
                model_client = await clients.enter_async_context(httpx.AsyncClient(
                    timeout=8.0, transport=model_transport, trust_env=False,
                ))
                model = make_model(model_key, model_client)
            app.state.classifier = IntentClassifier(model) if model is not None else None
            app.state.catalog_tool = catalog_tool(app.state.gateway)
            app.state.knowledge = PolicyKnowledge(model)
            app.state.assistant_graph = build_assistant_graph(
                app.state.gateway,
                app.state.classifier,
                app.state.catalog_tool,
                app.state.knowledge,
            )
            app.state.conversations = ConversationStore()
            yield

    app = FastAPI(title="宠物洗护 FastAPI 助手", lifespan=lifespan)
    if FRONTEND.is_dir():
        @app.get("/", include_in_schema=False)
        async def assistant_home():
            return RedirectResponse("/assistant")

        # 聊天页面和接口使用同一个源，登录凭证无需跨端口传递。
        @app.get("/assistant", include_in_schema=False)
        async def assistant_page():
            return FileResponse(FRONTEND / "assistant" / "order-assistant.html")

        @app.get("/assistant/static/order-assistant.js", include_in_schema=False)
        async def assistant_script():
            return FileResponse(FRONTEND / "assistant" / "order-assistant.js")

        app.mount("/assistant/assets", StaticFiles(directory=FRONTEND / "assets"))

    @app.exception_handler(RequestValidationError)
    async def handle_validation_error(request: Request, exc: RequestValidationError):
        # Keep request values, including submitted passwords, out of error responses.
        details = [{key: error[key] for key in ("loc", "msg", "type")} for error in exc.errors()]
        return JSONResponse(status_code=422, content={"detail": details})

    @app.get("/health", tags=["服务"])
    async def health():
        result = {"status": "ok", "mode": "demo" if demo else "java"}
        if model_key:
            result["intent_provider"] = "dashscope"
        return result

    @app.post("/auth/login", tags=["账号"], response_model=LoginResult)
    async def login(body: LoginRequest, request: Request, response: Response):
        response.headers["Cache-Control"] = "no-store"
        return await request.app.state.gateway.login(body.username, body.password.get_secret_value())

    @app.get("/orders", tags=["订单"], response_model=OrderPage)
    async def list_orders(
        request: Request, response: Response, token: Annotated[str, Depends(require_token)],
        status: OrderStatus | None = None,
    ):
        response.headers["Cache-Control"] = "no-store"
        return await request.app.state.gateway.list_orders(token, status)

    app.include_router(assistant_router)
    return app


app = create_app(
    demo=os.getenv("PET_WASH_DEMO", "").lower() == "true",
    gateway_url=os.getenv("PET_WASH_GATEWAY_URL", "http://127.0.0.1:8080"),
    model_key=os.getenv("PET_WASH_DASHSCOPE_API_KEY", "").strip(),
)
