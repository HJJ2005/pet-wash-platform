# Python 3.14 | langchain==1.5.2 | langgraph==1.2.24 | langchain-openai==1.8.5
import asyncio
import json
import os

import httpx
from langchain.agents import create_agent
from langchain.tools import tool
from langchain_openai import ChatOpenAI
from typing import Any
from langchain.agents.middleware import AgentState, before_model
from langgraph.runtime import Runtime

from gateway import JavaGateway
from web_assistant.catalog import catalog_tool


async def main():
    calls = []
    question = input("你：")
    async with httpx.AsyncClient(
        base_url=os.getenv("PET_WASH_GATEWAY_URL", "http://127.0.0.1:8080"),
        timeout=5,
        trust_env=False,
    ) as client:
        catalog = catalog_tool(JavaGateway(client))

        @before_model
        def log_model_step(
                state: AgentState, runtime: Runtime
        ) -> dict[str, Any] | None:
            print(f"[middleware] 即将调用模型，消息数={len(state['messages'])}")
            return None
        @tool
        async def search_wash_services(
            keyword: str | None = None,
            audience: str | None = None,
            max_price: float | None = None,
        ) -> str:
            """只读查询 Java 服务目录。用户提到具体服务名称或关键词时，必须把原词填入 keyword，例如“上门洗护多少钱”传 keyword="上门洗护"；audience 只填用户明确说明的宠物类型，max_price 只填用户明确说出的预算。只有用户询问全部服务时才可以不传筛选条件。"""
            args = {
                "keyword": keyword,
                "audience": audience,
                "max_price": max_price,
            }
            items = await catalog.ainvoke({
                **args,
            })
            rows = [item.model_dump(mode="json") for item in items]
            calls.append({"args": args, "items": rows})
            return json.dumps(rows, ensure_ascii=False)

        model = ChatOpenAI(
            model="qwen-plus",
            api_key=os.environ["PET_WASH_DASHSCOPE_API_KEY"],
            base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
            use_responses_api=False,
            temperature=0,
            max_retries=0,
        )
        agent = create_agent(
            middleware=[log_model_step],
            model=model,
            tools=[search_wash_services],
            system_prompt=(
                "服务和价格问题必须先查目录。只把用户明确说出的条件作为筛选条件。"
                "用户问某个具体服务的价格或信息时，服务名称关键词必须传给 keyword；"
                "例如‘上门洗护多少钱’应使用 keyword='上门洗护'。"
                "不要在具体服务查询中省略 keyword 后返回无关的低价项目。"
                "回答必须依据工具结果；无匹配时不得猜测优惠或未上线服务。"
                "只陈述工具结果支持的信息，不主动举例目录未返回的宠物类型、其他规格或加项服务；"
                "用户只问单项服务时，直接回答该服务的价格、时长和已返回的服务内容。"
                "你不能创建或修改服务、订单，也不能声称预约已完成。"
            ),
        )
        result = await agent.ainvoke({
            "messages": [{"role": "user", "content": question}]
        })

    if not calls:
        print("没有执行目录查询，不能确认服务或价格。")
    elif not any(call["items"] for call in calls):
        print("已查 Java 目录，但没有匹配服务；不推测优惠或未上线项目。")
    else:
        print("AI：", result["messages"][-1].content)
    for call in calls:
        print("工具参数/本次匹配数：", call["args"], len(call["items"]))
        print("Java目录原始结果：", json.dumps(call["items"], ensure_ascii=False))


asyncio.run(main())
