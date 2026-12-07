from gateway import OrderPage

STATUS_LABELS = {
    1: "待付款",
    2: "待服务",
    3: "服务中",
    4: "待确认",
    5: "服务已完成",
    6: "已取消",
    7: "已退款",
}
STATUS_WORDS = {
    1: ("待付款", "未付款", "未支付", "待支付"),
    2: ("待服务", "已付款", "已支付"),
    3: ("服务中", "进行中"),
    4: ("待确认",),
    5: ("已完成", "完成的"),
    6: ("已取消", "取消的"),
    7: ("已退款", "退款的"),
}
FAQ = {
    "cancel": (("怎么取消", "如何取消", "取消订单"), "在「我的订单」中打开待付款订单，可按页面提示取消。"),
    "refund": (("怎么退款", "如何退款", "申请退款", "退钱"), "请打开「我的订单」查看可用操作。当前系统中的支付和退款为演示流程。"),
    "price": (("价格", "多少钱", "收费"), "请打开服务列表查看对应项目的价格，以页面展示为准。"),
    "booking": (("预约", "到店", "上门"), "请在服务列表选择项目，填写预约信息。上门服务还需要填写联系信息和地址。"),
    "hours": (("营业时间", "几点", "地址在哪"), "这里暂未配置门店营业时间和地址，请联系门店确认。"),
}


def faq_answer(message: str) -> str | None:
    for keywords, answer in FAQ.values():
        if any(word in message for word in keywords):
            return answer
    return None


def order_status(message: str) -> int | None:
    for status, keywords in STATUS_WORDS.items():
        if any(word in message for word in keywords):
            return status
    return None


def order_answer(page: OrderPage) -> str:
    if not page.records:
        return "没有查到符合条件的订单。"
    lines = [f"查到 {page.total} 笔订单，下面是最近 {len(page.records)} 笔。"]
    for order in page.records:
        lines.append(f"{order.number}：{STATUS_LABELS[order.status]}")
    return "\n".join(lines)
