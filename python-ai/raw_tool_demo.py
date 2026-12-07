# Python 3.10+ | openai==3.57.0 | Chat Completions
import asyncio, json, os, httpx
from openai import AsyncOpenAI
client = AsyncOpenAI(api_key=os.environ["PET_WASH_DASHSCOPE_API_KEY"], base_url="https://dashscope.aliyuncs.com/compatible-mode/v1")
TOOL = [{"type":"function","function":{"name":"search_wash_services","description":"只读查Java服务目录。keyword填服务关键词；audience仅在用户明确说出大型犬、小型犬、猫等具体对象时填写，只说“宠物”或未说明时省略。","parameters":{"type":"object","properties":{"keyword":{"type":"string"},"audience":{"type":"string"},"max_price":{"type":"number","minimum":0}},"additionalProperties":False}}}]
def searchable(x): return " ".join(str(x.get(k) or "") for k in ("name","category","suitFor","subtitle","includes","description")).casefold()
def matches(term, value):
    aliases = {"洗浴": ("洗澡", "洗护", "wash"), "大型犬": ("大犬",), "小型犬": ("小犬",)}
    return not term or term.casefold() in ("宠物", "犬猫", "动物") or term.casefold() in value or any(a in value for a in aliases.get(term, ()))
async def search(java, keyword=None, audience=None, max_price=None):
    r = await java.get("/api/catalog/list", params={"page": 1, "size": 50}); r.raise_for_status()
    rows = r.json()["records"]
    found = [x for x in rows if x.get("status") == "ON_SALE" and (x.get("durationMinutes") or 0) > 0
             and matches(keyword, searchable(x)) and matches(audience, searchable(x))
             and (max_price is None or float(x["price"]) <= max_price)]
    found = sorted(found, key=lambda x: (float(x["price"]), x["id"]))[:5]
    return [{"id":x["id"], "name":x["name"], "price":x["price"], "minutes":x["durationMinutes"], "suitFor":x["suitFor"],"subtitle":x["subtitle"],"includes":x["includes"], "description":x["description"]} for x in found]
async def main():
    messages = [{"role":"system","content":"问服务、价格、推荐时先查目录。只在用户明确提供具体宠物类型时填写audience；只说“宠物”时省略。价格以工具结果为准。你不能创建或修改服务或订单，也不得声称预约已完成。没有匹配时，不推测优惠或未上线项目。"}]
    messages.append({"role":"user","content":input("你：")}); results = []; tool_called = False
    async with httpx.AsyncClient(base_url=os.getenv("PET_WASH_GATEWAY_URL", "http://127.0.0.1:8080"), timeout=5, trust_env=False) as java:
        for _ in range(3):
            res = await client.chat.completions.create(model="qwen-plus", messages=messages, tools=TOOL, tool_choice="auto", temperature=0)
            msg = res.choices[0].message
            if not msg.tool_calls:
                if not tool_called:
                    print("模型未调用目录工具；不能确认服务或价格。结束原因：", res.choices[0].finish_reason)
                elif not results:
                    print("已查 Java 目录，但没有匹配服务；不推测优惠或未上线项目。")
                else:
                    print("AI 推荐：", msg.content)
                print("Java目录原始结果：", json.dumps(results, ensure_ascii=False)); return
            messages.append(msg.model_dump(exclude_none=True))
            for call in msg.tool_calls:
                if call.function.name != "search_wash_services": raise ValueError("未知工具")
                args = json.loads(call.function.arguments); tool_called = True; data = await search(java, **args); results.extend(data)
                print("工具参数/本次匹配数：", args, len(data))
                messages.append({"role":"tool", "tool_call_id":call.id, "content":json.dumps(data, ensure_ascii=False)})
        print("达到3轮调用上限；目录结果：", json.dumps(results, ensure_ascii=False))
asyncio.run(main())
