"""Deterministic rule/keyword layer for customer-service intent recognition."""
from __future__ import annotations

import re
from dataclasses import dataclass, field

# Patterns are evaluated against normalized user data only; they never alter system rules.
_RULES: dict[str, tuple[tuple[re.Pattern[str], float], ...]] = {
    "HUMAN": (
        (re.compile(r"转人工|人工客服|找人工|人工坐席|真人客服|人工服务|转接人工|客服电话"), 1.0),
        (re.compile(r"我要\s*人工|人工\s*处理|^人工$|活人|真人|不要机器人"), 0.95),
    ),
    "COMPLAINT": (
        (re.compile(r"投诉|举报|差评|态度差|服务差|虚假宣传|骗人|消协|工商|要说法|非常不满意|很不满意"), 0.95),
        (re.compile(r"我要.{0,3}投诉|要求赔偿|曝光|破服务|找你们领导|什么破|太差|描述完全不一样"), 0.85),
    ),
    "REFUND_RETURN": (
        (re.compile(r"退款|退货|退换|退钱|申请退|售后退款|退掉|退不了|不想要了|质量问题|商品破损|少件|漏发|少发|破损|坏了|坏掉"), 0.95),
        (re.compile(r"(怎么|如何|想|要|申请|能).{0,5}(退|售后)"), 0.9),
    ),
    "MODIFY_ADDRESS": (
        (re.compile(r"(改|修改|更换|换|更改|变更).{0,6}(地址|收货地址|送货地点)"), 0.95),
        (re.compile(r"(地址|收货地址|送货地点).{0,6}(错|改|修改|换|不对)"), 0.9),
        (re.compile(r"收货地址|配送地址|送货地点"), 0.8),
    ),
    "URGENT": (
        (re.compile(r"催单|催发货|催促|加急|急用|着急|尽快|马上|快点|赶紧|什么时候发货|还没发货|今天发|急"), 0.95),
        (re.compile(r"(快|尽快).{0,6}(发货|处理|回复)|催.{0,3}(发货|物流|一下)"), 0.85),
    ),
    "INVENTORY": (
        (re.compile(r"(库存|有货|有库存|缺货|补货|售罄|还能买|还有货|剩余).{0,10}(吗|多少|情况|状态|没|？|\?)?"), 0.95),
        (re.compile(r"有货吗|还有货吗|还能买吗|缺货了吗|剩多少|库存查询|还有没有|有没有货|有货没|卖完了吗|能买吗"), 0.95),
    ),
    "LOGISTICS": (
        (re.compile(r"(物流|快递|包裹|运单|配送|签收|我的件).{0,12}(到哪|哪了|状态|信息|进度|轨迹|更新|没收到|什么时候|多久|查|单号|没动静|不动|送到|还没到|没到|没送来|还没收到|没更新)"), 0.95),
        (re.compile(r"(查|查询|看看).{0,8}(物流|快递|运单|包裹|轨迹)"), 0.95),
        (re.compile(r"快递到哪|物流到哪|运单轨迹|包裹到哪|快递怎么一直不动|快递一直没到"), 1.0),
    ),
    "PRODUCT_INFO": (
        (re.compile(r"(商品|产品).{0,10}(信息|详情|介绍|规格|参数|材质|颜色|尺码|怎么样|是什么|有哪些|多少钱|价格)"), 0.95),
        (re.compile(r"(介绍|了解|说说).{0,4}(商品|产品)|这个(商品|产品)|多少钱|什么材质|有什么特点|什么颜色"), 0.85),
    ),
    "ORDER_STATUS": (
        (re.compile(r"订单.{0,10}(状态|进度|详情|怎么样|查询|查一下|查下|在哪|到哪|看看|情况|处理)"), 0.95),
        (re.compile(r"(查|查询|看看).{0,8}订单|我的订单|订单号|我下的单|我买的东西"), 0.9),
        (re.compile(r"订单状态|订单进度|订单查询|订单详情"), 1.0),
    ),
}

# Weak context keywords are only supporting evidence; they must not override strong intents.
_SUPPORT_WEIGHTS: dict[str, tuple[re.Pattern[str], float]] = {
    "ORDER_STATUS": (re.compile(r"订单"), 0.45),
    "LOGISTICS": (re.compile(r"物流|快递|包裹|运单"), 0.45),
    "PRODUCT_INFO": (re.compile(r"商品|产品"), 0.4),
    "INVENTORY": (re.compile(r"库存|有货|缺货"), 0.45),
    "REFUND_RETURN": (re.compile(r"退"), 0.4),
    "MODIFY_ADDRESS": (re.compile(r"地址"), 0.45),
    "COMPLAINT": (re.compile(r"不满|差评"), 0.45),
    "URGENT": (re.compile(r"急|催"), 0.45),
    "HUMAN": (re.compile(r"人工|客服"), 0.4),
}


@dataclass
class RuleResult:
    scores: dict[str, float] = field(default_factory=dict)
    positions: dict[str, int] = field(default_factory=dict)


class RuleIntentLayer:
    def match(self, text: str) -> RuleResult:
        source = str(text or "")
        result = RuleResult()
        for intent, patterns in _RULES.items():
            matched_weights: list[float] = []
            first_pos: int | None = None
            for pattern, weight in patterns:
                for match in pattern.finditer(source):
                    matched_weights.append(weight)
                    if first_pos is None or match.start() < first_pos:
                        first_pos = match.start()
                    break
            support = _SUPPORT_WEIGHTS.get(intent)
            if support is not None:
                match = support[0].search(source)
                if match:
                    if not matched_weights:
                        matched_weights.append(support[1])
                    else:
                        matched_weights.append(support[1])
                    if first_pos is None or match.start() < first_pos:
                        first_pos = match.start()
            if matched_weights:
                base = max(matched_weights)
                distinct = len(matched_weights)
                score = min(1.0, base + (0.03 * min(2, distinct - 1) if base >= 0.8 else 0.0))
                result.scores[intent] = round(score, 4)
                result.positions[intent] = first_pos if first_pos is not None else 0
        return result


__all__ = ["RuleIntentLayer", "RuleResult"]
