from decimal import Decimal

from langchain_core.tools import StructuredTool

from gateway import CatalogItem, JavaGateway


def bookable(item: CatalogItem) -> bool:
    # 和主站首页采用相同的服务判定：实物商品没有可预约的服务时长。
    return item.status == "ON_SALE" and (item.durationMinutes or 0) > 0


def searchable_text(item: CatalogItem) -> str:
    return " ".join(filter(None, (
        item.name, item.category, item.suitFor, item.subtitle, item.includes, item.description,
    ))).casefold()


def catalog_tool(gateway: JavaGateway) -> StructuredTool:
    async def search(
        keyword: str | None = None, audience: str | None = None, max_price: float | None = None,
    ) -> list[CatalogItem]:
        # 价格和上下架状态来自目录服务，模型只提供搜索条件。
        first = await gateway.catalog(1)
        items = list(first.records)
        if items:
            pages = (first.total - 1) // len(items) + 1
            for page in range(2, pages + 1):
                items.extend((await gateway.catalog(page)).records)

        budget = Decimal(str(max_price)) if max_price is not None else None
        aliases = {
            "洗澡": ("洗澡", "洗护", "沐浴", "wash"),
            "大型犬": ("大型犬", "大犬", "大型狗"),
            "小型犬": ("小型犬", "小犬", "小型狗"),
        }

        def matches(term: str | None, text: str) -> bool:
            return term is None or any(word in text for word in aliases.get(term, (term.casefold(),)))

        matched = [
            item for item in items
            if bookable(item) and (budget is None or item.price <= budget)
            and matches(keyword, searchable_text(item)) and matches(audience, searchable_text(item))
        ]
        return sorted(matched, key=lambda item: (item.price, item.id))[:5]

    return StructuredTool.from_function(
        coroutine=search, name="search_wash_services",
        description="根据服务名称、适用对象和预算查询 Java 服务目录。只读，最多返回五个结果。",
    )
