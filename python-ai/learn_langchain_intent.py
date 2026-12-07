"""用 LangChain 把一句订单查询转换成结构化数据。"""

import os
import sys
from typing import Literal

from langchain_openai import ChatOpenAI
from pydantic import BaseModel, Field


class IntentResult(BaseModel, extra="forbid"):
    # 这个练习只区分查询本人订单和其他问题。
    intent: Literal["orders", "unknown"]
    status: int | None = Field(ge=1, le=7, strict=True)


def main() -> None:
    message = sys.argv[1] if len(sys.argv) > 1 else "我还有没付款的预约吗？"
    api_key = os.getenv("PET_WASH_DASHSCOPE_API_KEY", "").strip()
    if not api_key:
        raise SystemExit("请先设置 PET_WASH_DASHSCOPE_API_KEY 环境变量。")

    # 百炼支持 OpenAI 兼容接口，所以这里用 ChatOpenAI 调用千问。
    model = ChatOpenAI(
        model="qwen-plus",
        api_key=api_key,
        base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
        use_responses_api=False,
        extra_body={"enable_thinking": False},
        temperature=0,
        timeout=10,
        max_retries=0,
    )

    # JSON 模式要求提示词说明输出字段，返回结果再由 Pydantic 校验。
    classifier = model.with_structured_output(IntentResult, method="json_mode")
    result = classifier.invoke([
        ("system", """
你是宠物洗护预约助手的意图分类器。只输出包含 intent 和 status 的 JSON 对象。
查询本人已有订单或预约时，intent 为 orders。其他问题为 unknown。
订单状态：1 待付款、2 待服务、3 服务中、4 待确认、5 已完成、6 已取消、7 已退款。
没有指定状态，或 intent 为 unknown 时，status 为 null。
例如「帮我看看还没付款的订单」对应 {"intent":"orders","status":1}。
""".strip()),
        ("human", message),
    ])
    print(result.model_dump_json())


if __name__ == "__main__":
    main()
